package io.github.kangqiovo.rinlo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import io.github.kangqiovo.rinlo.ui.CallZoom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraEnumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.CapturerObserver
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RinloCamera2Capturer
import org.webrtc.RinloCaptureZoom
import org.webrtc.RtpSender
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

internal data class GroupVideoBudget(val width: Int, val height: Int, val fps: Int, val bps: Int)

internal fun groupVideoBudget(peers: Int, poor: Boolean): GroupVideoBudget {
    val count = peers.coerceAtLeast(1)
    val rate = (1_200_000 / count).coerceIn(48_000, 700_000)
    return when {
        poor || count >= 6 -> GroupVideoBudget(256, 144, 8, minOf(rate, 105_000))
        count >= 3 -> GroupVideoBudget(384, 216, 12, minOf(rate, 270_000))
        else -> GroupVideoBudget(640, 360, 20, rate)
    }
}

/**
 * Mesh media only. Membership, authorisation and the encrypted signalling lane
 * belong to the controller. One ADM, microphone and camera feed separate DTLS
 * connections. Peer keys are per join, never a nickname or a stable account ID.
 */
internal class GroupRtcMedia(app: Context, private val listener: Listener) {
    interface Listener {
        fun description(peer: String, offer: Boolean, sdp: String)
        fun candidate(peer: String, ice: IceCandidate)
        fun connection(peer: String, state: PeerConnection.PeerConnectionState)
        fun camera(enabled: Boolean, front: Boolean, canFlip: Boolean)
        fun failed(peer: String?)
        fun quality(peer: String, poor: Boolean, video: Boolean)
    }

    val preview = CallVideoSink(false)
    private val mutableZoom = MutableStateFlow<CallZoom?>(null)
    val zoomState: StateFlow<CallZoom?> = mutableZoom.asStateFlow()
    private val app = app.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean()
    private val peers = linkedMapOf<String, Link>()
    private var factory: PeerConnectionFactory? = null
    private var relay: RinloTurn? = null
    private var audio: JavaAudioDeviceModule? = null
    private var source: AudioSource? = null
    private var microphone: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var video: VideoTrack? = null
    private var muted = false
    private val wantsCamera = AtomicBoolean()
    private val cameraEpoch = AtomicLong()
    @Volatile private var capture: CameraVideoCapturer? = null
    @Volatile private var captureZoom: RinloCaptureZoom? = null
    @Volatile private var lensId: String? = null
    private var helper: SurfaceTextureHelper? = null
    private var firstFrameDeadline: Runnable? = null
    private var frontId: String? = null
    private var backId: String? = null
    private var usingFront = true
    @Volatile private var flipping = false
    private var currentFormat: GroupVideoBudget? = null

    private fun post(link: Link? = null, action: Listener.() -> Unit) {
        main.post { if (!closed.get() && link?.retired != true) listener.action() }
    }

    private fun serial(link: Link? = null, action: () -> Unit) {
        RinloRtcMedia.worker.execute {
            if (closed.get() || link?.retired == true) return@execute
            try {
                action()
            } catch (_: Exception) {
                post(link) { failed(link?.key) }
            } catch (_: LinkageError) {
                post(link) { failed(link?.key) }
            }
        }
    }

    fun open(turn: RinloTurn?, onMicrophone: (Boolean) -> Unit = {}) = serial {
        if (factory != null) return@serial
        check(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        RinloRtcMedia.initialize(app)
        relay = turn
        val adm = RinloRtcMedia.audioModule(app) { post { failed(null) } }.also { audio = it }
        val egl = RinloRtcMedia.egl.eglBaseContext
        val rtc = PeerConnectionFactory.builder().setAudioDeviceModule(adm)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl))
            .createPeerConnectionFactory().also { factory = it }
        val mic = rtc.createAudioSource(MediaConstraints()).also { source = it }
        microphone = rtc.createAudioTrack("group-audio", mic)
        applyMicrophone(muted, onMicrophone)
        val cameraSource = rtc.createVideoSource(false).also { videoSource = it }
        video = rtc.createVideoTrack("group-video", cameraSource).also {
            it.setEnabled(false)
            check(!it.enabled())
            it.addSink(preview)
        }
        peers.values.forEach { link -> serial(link) { link.open(rtc) } }
    }

    fun add(peer: String, initiator: Boolean, remote: CallVideoSink) = serial {
        if (peer.isBlank() || peer in peers) return@serial
        val link = Link(peer, initiator, remote)
        peers[peer] = link
        factory?.let { rtc -> serial(link) { link.open(rtc) } }
        adapt()
    }

    fun remove(peer: String) = serial {
        peers.remove(peer)?.close()
        adapt()
    }

    fun description(peer: String, offer: Boolean, sdp: String) = serial {
        val link = peers[peer] ?: return@serial
        serial(link) { link.receive(offer, sdp) }
    }

    fun candidate(peer: String, ice: IceCandidate) = serial {
        peers[peer]?.let { link -> serial(link) { link.ice(ice) } }
    }

    fun mute(muted: Boolean, onApplied: (Boolean) -> Unit = {}) = serial {
        applyMicrophone(muted, onApplied)
    }

    private fun applyMicrophone(mute: Boolean, onApplied: (Boolean) -> Unit) {
        val track = checkNotNull(microphone)
        val adm = checkNotNull(audio)
        if (mute) adm.setMicrophoneMute(true)
        // libwebrtc returns whether the value changed. New audio tracks already start enabled.
        if (track.enabled() == mute) track.setEnabled(!mute)
        check(track.enabled() == !mute)
        if (!mute) adm.setMicrophoneMute(false)
        muted = mute
        post { onApplied(mute) }
    }

    fun camera(enable: Boolean) {
        if (closed.get() || wantsCamera.getAndSet(enable) == enable) return
        val epoch = cameraEpoch.incrementAndGet()
        if (!enable) {
            mutableZoom.value = null
            preview.receive(false)
        }
        serial {
            if (!enable) {
                stopCamera()
                if (cameraEpoch.get() == epoch) reportCamera(epoch, false)
            } else if (wantsCamera.get() && cameraEpoch.get() == epoch) {
                try {
                    startCamera(epoch)
                } catch (_: Exception) {
                    cameraError(epoch)
                } catch (_: LinkageError) {
                    cameraError(epoch)
                }
            }
        }
    }

    private fun reportCamera(epoch: Long, enabled: Boolean) {
        val front = usingFront
        val switchable = enabled && !flipping && frontId != null && backId != null
        post { if (cameraEpoch.get() == epoch) camera(enabled, front, switchable) }
    }

    private fun startCamera(epoch: Long) {
        check(app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
        val cameras: CameraEnumerator = if (Camera2Enumerator.isSupported(app)) Camera2Enumerator(app)
            else Camera1Enumerator(true)
        frontId = cameras.deviceNames.firstOrNull(cameras::isFrontFacing)
        backId = cameras.deviceNames.firstOrNull(cameras::isBackFacing)
        val name = (if (usingFront) frontId else backId) ?: frontId ?: backId ?: cameras.deviceNames.first()
        usingFront = name == frontId
        lensId = name
        val observer = checkNotNull(videoSource).capturerObserver
        lateinit var zoom: RinloCaptureZoom
        // One transformation feeds the preview and every remote encoder. Ignore late
        // frames and zoom reports from a camera for which consent has been withdrawn.
        val approved = object : CapturerObserver by observer {
            override fun onFrameCaptured(frame: VideoFrame) {
                if (captureZoom === zoom && !closed.get() && wantsCamera.get() && cameraEpoch.get() == epoch) {
                    observer.onFrameCaptured(frame)
                }
            }
        }
        zoom = RinloCaptureZoom(approved) { value ->
            mutableZoom.update { previous ->
                if (captureZoom === zoom && !closed.get() && wantsCamera.get() && cameraEpoch.get() == epoch &&
                    (value == null || value.cameraId == lensId)
                ) value else previous
            }
        }
        captureZoom = zoom
        val events = object : CameraVideoCapturer.CameraEventsHandler {
            private fun error() = serial { cameraError(epoch) }
            override fun onCameraError(message: String) = error()
            override fun onCameraDisconnected() = error()
            override fun onCameraFreezed(message: String) = error()
            override fun onCameraOpening(name: String) {
                if (captureZoom === zoom && capture !is RinloCamera2Capturer) zoom.beginStockCamera(app, name)
            }
            override fun onFirstFrameAvailable() = serial {
                if (cameraEpoch.get() != epoch || !wantsCamera.get()) return@serial
                firstFrameDeadline?.let { main.removeCallbacks(it) }
                firstFrameDeadline = null
                reportCamera(epoch, true)
            }
            override fun onCameraClosed() = Unit
        }
        val capturer = if (cameras is Camera2Enumerator) RinloCamera2Capturer(app, name, events, zoom)
            else checkNotNull(cameras.createCapturer(name, events))
        capture = capturer
        val texture = checkNotNull(SurfaceTextureHelper.create("RinloGroupCamera", RinloRtcMedia.egl.eglBaseContext))
        helper = texture
        capturer.initialize(texture, app, zoom)
        if (closed.get() || !wantsCamera.get() || cameraEpoch.get() != epoch) return
        preview.receive(true)
        checkNotNull(video).setEnabled(true)
        check(video?.enabled() == true)
        adapt()
        firstFrameDeadline = Runnable { serial { cameraError(epoch) } }.also { main.postDelayed(it, 6_000L) }
        capturer.startCapture(640, 360, 20)
    }

    private fun cameraError(epoch: Long) {
        if (cameraEpoch.get() != epoch || !wantsCamera.compareAndSet(true, false)) return
        stopCamera()
        reportCamera(epoch, false)
    }

    // Never enqueue a worker task per dial tick. Camera2 and the digital fallback both
    // consume the latest valid ratio at frame cadence, tied to the exact capture session.
    fun zoom(source: CallZoom, ratio: Float) {
        val current = zoomState.value ?: return
        if (closed.get() || !wantsCamera.get() || flipping || !ratio.isFinite() ||
            source.cameraId != lensId || source.cameraId != current.cameraId ||
            source.captureSession != current.captureSession || source.digital != current.digital ||
            source.minRatio != current.minRatio || source.maxRatio != current.maxRatio) return
        val target = ratio.coerceIn(current.minRatio, current.maxRatio)
        if (current.digital) captureZoom?.requestDigital(current.cameraId, target, current.captureSession)
        else (capture as? RinloCamera2Capturer)?.zoom(current.cameraId, target, current.captureSession)
    }

    fun flip() = serial {
        val current = capture ?: return@serial
        if (!wantsCamera.get() || flipping || frontId == null || backId == null) return@serial
        val epoch = cameraEpoch.get()
        flipping = true
        val target = checkNotNull(if (usingFront) backId else frontId)
        lensId = target
        mutableZoom.value = null
        reportCamera(epoch, true)
        try {
            current.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
                override fun onCameraSwitchDone(isFrontCamera: Boolean) = serial switched@{
                    if (cameraEpoch.get() != epoch || capture !== current) return@switched
                    usingFront = isFrontCamera
                    flipping = false
                    reportCamera(epoch, true)
                }
                override fun onCameraSwitchError(message: String) = serial { cameraError(epoch) }
            }, target)
        } catch (_: RuntimeException) {
            cameraError(epoch)
        }
    }

    private fun stopCamera() {
        firstFrameDeadline?.let { main.removeCallbacks(it) }
        firstFrameDeadline = null
        val oldCamera = capture
        capture = null
        captureZoom = null
        lensId = null
        mutableZoom.value = null
        flipping = false
        preview.receive(false)
        runCatching { video?.setEnabled(false) }
        peers.values.forEach { it.adapt() }
        runCatching { oldCamera?.stopCapture() }
        runCatching { oldCamera?.dispose() }
        runCatching { helper?.dispose() }
        helper = null
    }

    private fun adapt() {
        val allWeak = peers.isNotEmpty() && peers.values.all { it.weak }
        val size = groupVideoBudget(peers.size, allWeak)
        if (size != currentFormat && videoSource != null) {
            videoSource?.adaptOutputFormat(size.width, size.height, size.fps)
            currentFormat = size
        }
        peers.values.forEach { it.adapt() }
    }

    fun sample() = serial {
        peers.values.forEach { link -> serial(link) { link.sample() } }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        wantsCamera.set(false)
        cameraEpoch.incrementAndGet()
        mutableZoom.value = null
        preview.receive(false)
        RinloRtcMedia.worker.execute {
            runCatching { microphone?.setEnabled(false) }
            stopCamera()
            peers.values.forEach { it.close() }
            peers.clear()
            runCatching { video?.dispose() }
            runCatching { videoSource?.dispose() }
            runCatching { microphone?.dispose() }
            runCatching { source?.dispose() }
            runCatching { factory?.dispose() }
            runCatching { audio?.release() }
            relay = null
        }
    }

    private inner class Link(
        val key: String,
        val initiator: Boolean,
        val remote: CallVideoSink,
    ) : PeerConnection.Observer {
        @Volatile var retired = false
        var weak = false
        private var healthySamples = 0
        private var pc: PeerConnection? = null
        private var sender: RtpSender? = null
        private var receiver: VideoTrack? = null
        private var early: String? = null
        private var settingRemote = false
        private var remoteSet = false
        private var localSet = false
        private val pending = mutableListOf<IceCandidate>()
        private val network = RtcNetworkSample()
        private var wasVideo = false
        private var budget: GroupVideoBudget? = null
        private var sending = false

        fun open(rtc: PeerConnectionFactory) {
            val connection = checkNotNull(rtc.createPeerConnection(RinloRtcMedia.configuration(relay), this))
            pc = connection
            connection.addTrack(checkNotNull(microphone), listOf("rinlo"))
            // Reserve one bidirectional m=video line. A disabled local camera never
            // authorises capture on this side, even if the other participant sends video.
            sender = connection.addTrack(checkNotNull(video), listOf("rinlo"))
            adapt()
            if (initiator) create(true)
            else early?.let { early = null; receive(true, it) }
        }

        private fun create(offer: Boolean) {
            val connection = checkNotNull(pc)
            val observer = sdpObserver { description ->
                val value = checkNotNull(description)
                check(validRtcDescription(value.description, video = true))
                connection.setLocalDescription(sdpObserver {
                    localSet = true
                    adapt(force = true)
                    post(this) { this.description(key, offer, value.description) }
                }, value)
            }
            if (offer) connection.createOffer(observer, MediaConstraints())
            else connection.createAnswer(observer, MediaConstraints())
        }

        fun receive(offer: Boolean, sdp: String) {
            if (initiator == offer || settingRemote || remoteSet || !validRtcDescription(sdp, video = true)) return
            val connection = pc
            if (connection == null) {
                if (offer && early == null) early = sdp
                return
            }
            if (!offer && !localSet) return
            settingRemote = true
            val type = if (offer) SessionDescription.Type.OFFER else SessionDescription.Type.ANSWER
            connection.setRemoteDescription(sdpObserver {
                remoteSet = true
                val track = connection.receivers.mapNotNull { it.track() as? VideoTrack }.singleOrNull()
                receiver = checkNotNull(track)
                remote.receive(true)
                track.addSink(remote)
                pending.forEach { connection.addIceCandidate(it) }
                pending.clear()
                if (offer) create(false) else adapt(force = true)
            }, SessionDescription(type, sdp))
        }

        fun ice(candidate: IceCandidate) {
            if (remoteSet) pc?.addIceCandidate(candidate)
            else if (pending.size < 128) pending.add(candidate)
        }

        private fun sdpObserver(complete: (SessionDescription?) -> Unit) = object : SdpObserver {
            override fun onSetSuccess() = serial(this@Link) { complete(null) }
            override fun onCreateSuccess(value: SessionDescription) = serial(this@Link) { complete(value) }
            override fun onCreateFailure(message: String) = post(this@Link) { failed(key) }
            override fun onSetFailure(message: String) = post(this@Link) { failed(key) }
        }

        fun sample() {
            pc?.getStats { report ->
                serial(this) {
                    val poor = network.isPoor(report)
                    val old = weak
                    if (poor) {
                        healthySamples = 0
                        weak = true
                    } else if (++healthySamples >= 3) weak = false
                    if (old != weak) this@GroupRtcMedia.adapt()
                    val visible = remote.hasVideo()
                    if (old != weak || wasVideo != visible) {
                        wasVideo = visible
                        val slow = weak
                        post(this) { quality(key, slow, visible) }
                    }
                }
            }
        }

        fun adapt(force: Boolean = false) {
            val output = sender ?: return
            // Keep the disabled track attached until both descriptions are set.
            // The peer must receive the original stream ID even for an audio-only join.
            if (!localSet || !remoteSet) return
            val target = groupVideoBudget(peers.size, weak)
            val enabled = capture != null && wantsCamera.get()
            if (!force && budget == target && sending == enabled) return
            // Detach without transferring ownership of the shared track to any
            // one connection. Removing one member must not dispose the camera.
            runCatching {
                if (force || budget == null || sending != enabled) {
                    check(output.setTrack(if (enabled) video else null, false))
                    sending = enabled
                }
                val parameters = output.parameters
                parameters.encodings.forEach {
                    it.maxBitrateBps = target.bps
                    it.maxFramerate = target.fps
                    it.active = enabled
                }
                if (output.setParameters(parameters)) budget = target
                else pc?.setBitrate(null, null, target.bps + 64_000)
            }.onFailure { runCatching { pc?.setBitrate(null, null, target.bps + 64_000) } }
        }

        fun close() {
            retired = true
            remote.receive(false)
            pending.clear()
            early = null
            runCatching { receiver?.removeSink(remote) }
            runCatching { pc?.dispose() }
            pc = null
        }

        override fun onIceCandidate(candidate: IceCandidate) = post(this) { this.candidate(key, candidate) }
        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) = post(this) { connection(key, state) }
        override fun onDataChannel(channel: DataChannel) {
            RinloRtcMedia.worker.execute { runCatching { channel.close(); channel.dispose() } }
        }
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onRenegotiationNeeded() = Unit
        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
    }
}
