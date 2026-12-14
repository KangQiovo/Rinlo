package io.github.kangqiovo.rinlo

import android.content.Context
import io.github.kangqiovo.rinlo.ui.CallZoom
import org.webrtc.RinloCamera2Capturer
import org.webrtc.RinloCaptureZoom
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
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
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.Logging
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

/** Stable frame destinations. An Activity may disappear without disposing the peer's native tracks. */
internal class CallVideoSink(
    private var enabled: Boolean = true,
    private val firstFrame: () -> Unit = {},
) : VideoSink {
    // During a window hand-off both renderers can briefly be attached. Retiring either must
    // leave the other alive, including when the Activity is resumed before a recompose.
    private val outputs = LinkedHashSet<VideoSink>()
    @Volatile private var lastFrameMs = 0L
    private val dimensions = kotlinx.coroutines.flow.MutableStateFlow(0f)
    val frameAspect: kotlinx.coroutines.flow.StateFlow<Float> get() = dimensions

    @Synchronized fun attach(renderer: VideoSink) { outputs.add(renderer) }
    @Synchronized fun detach(renderer: VideoSink) { outputs.remove(renderer) }
    @Synchronized fun receive(value: Boolean) {
        enabled = value
        if (!enabled) { lastFrameMs = 0L; dimensions.value = 0f }
    }

    fun hasVideo(): Boolean = lastFrameMs.let { it > 0 && SystemClock.elapsedRealtime() - it < 3_000L }

    @Synchronized override fun onFrame(frame: VideoFrame) {
        if (!enabled) return
        if (frame.rotatedHeight > 0) {
            val ratio = frame.rotatedWidth.toFloat() / frame.rotatedHeight
            if (ratio != dimensions.value) dimensions.value = ratio
        }
        val returning = !hasVideo()
        lastFrameMs = SystemClock.elapsedRealtime()
        if (returning) firstFrame()
        outputs.forEach { it.onFrame(frame) }
    }
}

/** A single serial worker also orders teardown of a previous account before acquiring the next camera. */
internal class RinloRtcMedia(
    private val app: Context,
    private val video: Boolean,
    private val listener: Listener,
    private val useHardwareZoom: Boolean = true,
    private val modeSwitching: Boolean = true,
) {
    interface Listener {
        fun localDescription(sdp: String)
        fun localCandidate(candidate: IceCandidate)
        fun localCandidatesRemoved(addresses: Set<String>) = Unit
        fun connection(state: PeerConnection.PeerConnectionState)
        fun camera(front: Boolean, canSwitch: Boolean)
        fun zoom(value: CallZoom?) = Unit
        fun failed(problem: Int)
        fun quality(poor: Boolean, hasVideo: Boolean) = Unit
        fun modeReady(ready: Boolean) = Unit
        fun localNegotiation(offer: Boolean, sdp: String) = Unit
        fun iceRegathering(generation: Int) = Unit
        fun iceRestart(offer: Boolean, generation: Int, sdp: String) = Unit
        fun iceCancelled(generation: Int) = Unit
        fun iceFailed() = connection(PeerConnection.PeerConnectionState.FAILED)
        fun modeMessage(message: String) = Unit
        fun videoModeFailed() = Unit
        fun firstRemoteFrame() = Unit
    }

    val preview = CallVideoSink(video)
    // Display a newly live track immediately. Network stats still sample only every two seconds.
    val remote = CallVideoSink(video) { notifyMain { firstRemoteFrame() } }
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean()
    private var factory: PeerConnectionFactory? = null
    private var peer: PeerConnection? = null
    private var audio: JavaAudioDeviceModule? = null
    private var microphone: AudioTrack? = null
    private var audioSource: AudioSource? = null
    @Volatile private var camera: CameraVideoCapturer? = null
    @Volatile private var captureZoom: RinloCaptureZoom? = null
    private var frontId: String? = null
    private var backId: String? = null
    private var usingFront = false
    private var helper: SurfaceTextureHelper? = null
    private var localVideo: VideoTrack? = null
    private var remoteVideo: VideoTrack? = null
    private var videoSource: VideoSource? = null
    private val videoRequested = AtomicBoolean(video)
    private var supportsMode = false
    private var initiator = false
    private enum class Exchange { IDLE, CREATING, WAIT_ANSWER, APPLYING, WAIT_CHANNEL, READY, STOPPED }
    private var exchange = Exchange.IDLE
    private var requestedMode = false
    private var supportsRestart = false
    private val negotiationTimeout = Runnable { negotiationFailed() }
    private val modeLock = Any()
    @Volatile private var modeOpen = false
    private var modeChannel: DataChannel? = null
    private var streaming = false
    private var remoteReady = false
    private var localReady = false
    private var published = false
    private var included = emptySet<String>()
    private val gathering = mutableListOf<IceCandidate>()
    private val queued = ArrayList<IceCandidate>()

    private var restart = newRestart()
    private fun newRestart() = CallIceRestart(main, ::serial,
        gathering = { generation ->
            included = emptySet()
            notifyMain { iceRegathering(generation) }
        },
        publish = { offer, generation, sdp -> notifyMain { iceRestart(offer, generation, sdp) } },
        cancelled = { generation -> notifyMain { iceCancelled(generation) } },
    )

    private fun notifyMain(event: Listener.() -> Unit) {
        main.post { if (!closed.get()) listener.event() }
    }

    private fun serial(action: () -> Unit) {
        worker.execute {
            if (closed.get()) return@execute
            try {
                action()
            } catch (_: Exception) {
                notifyMain { failed(R.string.rtc_media_failed) }
            } catch (_: LinkageError) {
                notifyMain { failed(R.string.rtc_media_failed) }
            }
        }
    }

    fun open(turn: RinloTurn?, offer: String?, deferCamera: Boolean = false) = serial {
        initialize(app)
        val adm = audioModule(app) { notifyMain { failed(R.string.rtc_media_failed) } }
        audio = adm
        val builder = PeerConnectionFactory.builder().setAudioDeviceModule(adm)
        initiator = offer == null
        supportsMode = modeSwitching && (offer == null || offer.advertisesMode())
        if (video || supportsMode) {
            builder.setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
        }
        val rtc = builder.createPeerConnectionFactory()
        factory = rtc
        val config = configuration(turn)
        val pc = checkNotNull(rtc.createPeerConnection(config, activeObserver))
        peer = pc
        if (closed.get()) return@serial
        val source = rtc.createAudioSource(MediaConstraints())
        audioSource = source
        microphone = rtc.createAudioTrack("rinlo-audio", source).also { pc.addTrack(it, streamIds) }
        // Older clients reject any extra media section in the initial invitation.
        if (video) {
            try {
                attachSender(pc)
                if (deferCamera) localVideo?.setEnabled(false) else prepareCamera()
            } catch (_: Exception) {
                notifyMain { failed(R.string.rtc_camera_failed) }
                return@serial
            }
        }
        if (offer == null) createLocal(pc, true)
        else setRemote(pc, SessionDescription.Type.OFFER, offer)
    }

    private fun attachSender(pc: PeerConnection) {
        localVideo?.let {
            if (pc.senders.none { sender -> sender.track() is VideoTrack }) pc.addTrack(it, streamIds)
            return
        }
        val rtc = checkNotNull(factory)
        val source = rtc.createVideoSource(false).also { videoSource = it }
        val track = rtc.createVideoTrack("rinlo-camera", source).also { localVideo = it }
        // A new VideoTrack starts enabled. libwebrtc may report "unchanged" as false.
        if (track.enabled() != video) track.setEnabled(video)
        check(track.enabled() == video)
        track.addSink(preview)
        pc.addTrack(track, streamIds)
    }

    private fun attachReceiver(pc: PeerConnection) {
        // Fetching receivers again invalidates the previous Java wrappers.
        if (remoteVideo != null) return
        val track = pc.receivers.mapNotNull { it.track() as? VideoTrack }.firstOrNull() ?: return
        remoteVideo = track
        if (track.enabled() != videoRequested.get()) track.setEnabled(videoRequested.get())
        track.addSink(remote)
    }

    private fun prepareCamera() {
        if (closed.get() || !videoRequested.get()) return
        val cameras: CameraEnumerator = if (Camera2Enumerator.isSupported(app)) Camera2Enumerator(app)
        else Camera1Enumerator(true)
        val names = cameras.deviceNames
        // Cycling Camera2 IDs can step from wide to telephoto on the same side.
        frontId = names.firstOrNull(cameras::isFrontFacing)
        backId = names.firstOrNull(cameras::isBackFacing)
        val name = frontId ?: backId ?: names.first()
        val front = name == frontId
        usingFront = front
        val source = checkNotNull(videoSource)
        lateinit var zoom: RinloCaptureZoom
        // Closing the capture session is asynchronous. Stop supplying frames to the encoder
        // on withdrawal of consent, even if the worker is still tearing down the old camera.
        val observer = source.capturerObserver
        val approved = object : CapturerObserver by observer {
            override fun onFrameCaptured(frame: VideoFrame) {
                if (captureZoom === zoom && videoRequested.get() && !closed.get()) observer.onFrameCaptured(frame)
            }
        }
        zoom = RinloCaptureZoom(approved) { value ->
            notifyMain { if (captureZoom === zoom && videoRequested.get()) this.zoom(value) }
        }
        captureZoom = zoom
        val cameraEvents = cameraEvents(zoom)
        val capturer = if (cameras is Camera2Enumerator && useHardwareZoom) {
            RinloCamera2Capturer(app, name, cameraEvents, zoom)
        } else checkNotNull(cameras.createCapturer(name, cameraEvents))
        camera = capturer
        helper = checkNotNull(SurfaceTextureHelper.create("RinloCamera", egl.eglBaseContext))
        capturer.initialize(helper, app, zoom)
        if (closed.get() || !videoRequested.get()) return
        capturer.startCapture(960, 540, 24)
        streaming = true
        val canSwitch = frontId != null && backId != null
        notifyMain { if (captureZoom === zoom && videoRequested.get()) camera(front, canSwitch) }
    }

    private fun createLocal(pc: PeerConnection, offer: Boolean) {
        val create = object : Sdp() {
            override fun onCreateSuccess(description: SessionDescription) = serial {
                pc.setLocalDescription(object : Sdp() {
                    override fun onSetSuccess() = serial {
                        localReady = true
                        if (pc.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE) publishLocal()
                        else main.postDelayed({ serial { publishLocal() } }, 1_800L)
                    }
                }, description)
            }
        }
        if (offer) pc.createOffer(create, MediaConstraints()) else pc.createAnswer(create, MediaConstraints())
    }

    // Bundle initial ICE into the encrypted description. Further network changes still trickle.
    private fun publishLocal() {
        if (!localReady || published) return
        var description = checkNotNull(peer?.localDescription).description
        if (supportsMode) {
            val firstMedia = description.indexOf("\nm=")
            check(firstMedia >= 0)
            description = description.substring(0, firstMedia + 1) + MODE_CAPABILITY + "\r\n" +
                description.substring(firstMedia + 1)
        }
        // Keep the Matrix description under its wire budget. With many network interfaces,
        // candidates exceeding the budget go through the existing trickle path instead.
        if (description.encodeToByteArray().size > 30_000) {
            description = description.lineSequence()
                .filterNot { it.startsWith("a=candidate:") || it == "a=end-of-candidates" }
                .joinToString("\r\n")
        }
        check(description.encodeToByteArray().size <= 30_000)
        included = description.lineSequence().filter { it.startsWith("a=candidate:") }
            .map { it.removePrefix("a=") }.toSet()
        published = true
        notifyMain { localDescription(description) }
        gathering.forEach(::candidate)
        gathering.clear()
    }

    private fun candidate(ice: IceCandidate) {
        if (!published) gathering.add(ice)
        else if (ice.sdp !in included) notifyMain { localCandidate(ice) }
    }

    fun answer(sdp: String) = serial { setRemote(checkNotNull(peer), SessionDescription.Type.ANSWER, sdp) }

    private fun setRemote(pc: PeerConnection, type: SessionDescription.Type, sdp: String) {
        require(validRtcDescription(sdp, video))
        pc.setRemoteDescription(object : Sdp() {
            override fun onSetSuccess() = serial {
                supportsMode = supportsMode && sdp.advertisesMode()
                if (video) attachReceiver(pc)
                remoteReady = true
                queued.forEach { pc.addIceCandidate(it) }
                queued.clear()
                if (type == SessionDescription.Type.OFFER) createLocal(pc, false)
                else if (requestedMode) negotiateMode()
            }
        }, SessionDescription(type, sdp))
    }

    fun ice(candidate: IceCandidate) = serial {
        if (remoteReady) peer?.addIceCandidate(candidate)
        else if (queued.size < 128) queued.add(candidate)
    }

    // Only the selected caller makes a single follow-up offer. This is optional: the
    // original call is already established and never uses this exchange to start media.
    fun negotiateMode() = modeTask {
        if (!initiator || !supportsMode || exchange != Exchange.IDLE) return@modeTask
        requestedMode = true
        if (!remoteReady) return@modeTask
        val pc = checkNotNull(peer)
        if (pc.signalingState() != PeerConnection.SignalingState.STABLE) return@modeTask
        exchange = Exchange.CREATING
        main.postDelayed(negotiationTimeout, 20_000L)
        attachSender(pc) // voice: a disabled track with no capturer or permissions
        bindMode(checkNotNull(pc.createDataChannel(MODE_LABEL, DataChannel.Init().apply { ordered = true })))
        createNegotiation(pc, offer = true)
    }

    fun receiveNegotiation(offer: Boolean, sdp: String) = modeTask {
        if (!supportsMode || !remoteReady || offer == initiator) return@modeTask
        if (exchange != (if (offer) Exchange.IDLE else Exchange.WAIT_ANSWER)) return@modeTask
        val pc = checkNotNull(peer)
        if (offer && pc.signalingState() != PeerConnection.SignalingState.STABLE) return@modeTask
        if (!validModeDescription(sdp) || !sameTransport(pc.remoteDescription?.description, sdp)) return@modeTask
        supportsRestart = sdp.advertisesIceRestart()
        exchange = Exchange.APPLYING
        if (offer) main.postDelayed(negotiationTimeout, 20_000L)
        val type = if (offer) SessionDescription.Type.OFFER else SessionDescription.Type.ANSWER
        pc.setRemoteDescription(modeSdp {
            if (offer) {
                attachSender(pc)
                createNegotiation(pc, offer = false)
            } else waitForChannel(pc)
        }, SessionDescription(type, sdp))
    }

    private fun createNegotiation(pc: PeerConnection, offer: Boolean) {
        val observer = modeSdp { result ->
            val description = checkNotNull(result)
            // Bundle reuses the established ICE pair. Do not repeat all gathered addresses or
            // start a fresh ICE generation when adding the optional media sections.
            val wire = description.description.lineSequence()
                .filterNot { it.startsWith("a=candidate:") || it == "a=end-of-candidates" }
                .joinToString("\r\n").withSessionAttribute(ICE_RESTART_CAPABILITY)
            check(validModeDescription(wire))
            pc.setLocalDescription(modeSdp {
                if (offer) exchange = Exchange.WAIT_ANSWER else waitForChannel(pc)
                notifyMain { localNegotiation(offer, wire) }
            }, description)
        }
        if (offer) pc.createOffer(observer, MediaConstraints()) else pc.createAnswer(observer, MediaConstraints())
    }

    fun requestIceRestart() = serial {
        if (supportsRestart && initiator && exchange == Exchange.READY) restart.start(checkNotNull(peer))
    }

    fun acceptIceRestart(offer: Boolean, sdp: String) = serial {
        if (supportsRestart && offer != initiator && exchange == Exchange.READY) {
            restart.receive(checkNotNull(peer), offer, sdp)
        }
    }

    private fun waitForChannel(pc: PeerConnection) {
        attachReceiver(pc)
        check(remoteVideo != null)
        exchange = Exchange.WAIT_CHANNEL
        modeChannel?.let(::reportModeState)
    }

    private fun modeSdp(complete: (SessionDescription?) -> Unit) = object : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = modeTask { complete(description) }
        override fun onSetSuccess() = modeTask { complete(null) }
        override fun onCreateFailure(message: String) = negotiationFailed()
        override fun onSetFailure(message: String) = negotiationFailed()
    }

    private fun modeTask(action: () -> Unit) = serial {
        if (exchange == Exchange.STOPPED) return@serial
        try {
            action()
        } catch (_: Exception) {
            abortNegotiation()
        } catch (_: LinkageError) {
            abortNegotiation()
        }
    }

    fun negotiationFailed() = serial { abortNegotiation() }

    private fun abortNegotiation() {
        if (exchange in setOf(Exchange.IDLE, Exchange.READY, Exchange.STOPPED)) return
        exchange = Exchange.STOPPED
        main.removeCallbacks(negotiationTimeout)
        val channel = synchronized(modeLock) { modeChannel.also { modeChannel = null } }
        if (channel != null) {
            releasePart { channel.unregisterObserver() }
            releaseMode(channel)
        }
        // Roll back an outstanding offer only. A stable description (including a callee
        // answer whose delivery failed) still carries the original audio and video.
        val pc = peer ?: return
        releasePart {
            val rollback = SessionDescription(SessionDescription.Type.ROLLBACK, "")
            val ignore = modeSdp {}
            when (pc.signalingState()) {
                PeerConnection.SignalingState.HAVE_LOCAL_OFFER -> pc.setLocalDescription(ignore, rollback)
                PeerConnection.SignalingState.HAVE_REMOTE_OFFER -> pc.setRemoteDescription(ignore, rollback)
                else -> Unit
            }
        }
    }

    private val network = RtcNetworkSample()

    fun sample() = serial {
        peer?.getStats { report ->
            serial {
                val poor = network.isPoor(report)
                val visible = remote.hasVideo()
                notifyMain { quality(poor, visible) }
            }
        }
    }

    fun mute(muted: Boolean) = serial {
        audio?.setMicrophoneMute(muted)
        microphone?.setEnabled(!muted)
    }

    // The controller owns consent and camera foreground-service promotion. Returning true
    // acknowledges a local request, not the receipt of frames or a remote approval.
    fun setVideoMode(enabled: Boolean): Boolean {
        if (closed.get() || enabled && !modeOpen) return false
        if (videoRequested.getAndSet(enabled) == enabled) return true
        if (!enabled) {
            preview.receive(false)
            remote.receive(false)
        }
        serial {
            if (!enabled) {
                stopVideo()
            } else if (videoRequested.get()) {
                try {
                    check(modeOpen)
                    for (track in listOf(checkNotNull(remoteVideo), checkNotNull(localVideo))) {
                        if (!track.enabled()) track.setEnabled(true)
                        check(track.enabled())
                    }
                    preview.receive(true)
                    remote.receive(true)
                    prepareCamera()
                } catch (_: Exception) {
                    videoUnavailable()
                } catch (_: LinkageError) {
                    videoUnavailable()
                }
            }
        }
        return true
    }

    private fun videoUnavailable() {
        if (!videoRequested.getAndSet(false)) return
        stopVideo()
        notifyMain { videoModeFailed() }
    }

    // Dispose just the capture pipeline. Do not replace the negotiated tracks, microphone,
    // audio device module, ICE transport or DTLS session while changing the call's mode.
    private fun stopVideo() {
        val oldCamera = camera
        val oldHelper = helper
        camera = null
        helper = null
        captureZoom = null
        preview.receive(false)
        remote.receive(false)
        releasePart { localVideo?.setEnabled(false) }
        releasePart { remoteVideo?.setEnabled(false) }
        releasePart { if (streaming) oldCamera?.stopCapture() }
        streaming = false
        releasePart { oldCamera?.dispose() }
        releasePart { oldHelper?.dispose() }
        notifyMain { zoom(null) }
    }

    fun toggleCamera(enabled: Boolean) = serial {
        if (!videoRequested.get() || streaming == enabled) return@serial
        try {
            val current = camera
            if (current == null) {
                if (enabled) {
                    checkNotNull(localVideo).setEnabled(true)
                    prepareCamera()
                }
                return@serial
            }
            if (enabled) current.startCapture(960, 540, 24)
            check(checkNotNull(localVideo).setEnabled(enabled))
            if (!enabled) current.stopCapture()
            streaming = enabled
        } catch (_: Exception) {
            if (modeOpen || !video) videoUnavailable() else notifyMain { failed(R.string.rtc_camera_failed) }
        }
    }

    fun switchCamera() = serial {
        val target = if (usingFront) backId else frontId
        val current = camera ?: return@serial
        if (!streaming || target == null || !videoRequested.get()) return@serial
        current.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) = serial done@{
                if (camera !== current || !videoRequested.get()) return@done
                usingFront = isFrontCamera
                notifyMain { if (this@RinloRtcMedia.camera === current && videoRequested.get()) camera(isFrontCamera, true) }
            }
            override fun onCameraSwitchError(message: String) = serial {
                notifyMain { if (this@RinloRtcMedia.camera === current && videoRequested.get()) camera(usingFront, false) }
            }
        }, target)
    }

    fun zoom(id: String, ratio: Float, captureSession: Long? = null) {
        if (closed.get() || !videoRequested.get() || !ratio.isFinite()) return
        if (captureZoom?.requestDigital(id, ratio, captureSession) != true) {
            (camera as? RinloCamera2Capturer)?.zoom(id, ratio, captureSession)
        }
    }

    // Reliable, ordered and scoped to this call's DTLS connection. Keep SDP, signalling
    // credentials and user data out of this channel. It carries only short control messages.
    fun sendMode(message: String): Boolean {
        if (message.length !in 1..MAX_MODE_BYTES || !message.all { it in ' '..'~' }) return false
        return synchronized(modeLock) {
            val channel = modeChannel ?: return false
            if (closed.get() || !modeOpen) return false
            try {
                channel.state() == DataChannel.State.OPEN && channel.bufferedAmount() < 4_096L &&
                    channel.send(DataChannel.Buffer(ByteBuffer.wrap(message.encodeToByteArray()), false))
            } catch (_: RuntimeException) { false }
        }
    }

    private fun reportModeState(channel: DataChannel) {
        if (modeChannel !== channel || exchange !in setOf(Exchange.WAIT_CHANNEL, Exchange.READY)) return
        val ready = channel.state() == DataChannel.State.OPEN
        if (ready == modeOpen) return
        if (ready) {
            exchange = Exchange.READY
            main.removeCallbacks(negotiationTimeout)
        }
        modeOpen = ready
        notifyMain { modeReady(ready) }
    }

    private fun bindMode(channel: DataChannel) {
        if (modeChannel != null) {
            releaseMode(channel)
            return
        }
        synchronized(modeLock) { modeChannel = channel }
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit
            override fun onStateChange() = modeTask { reportModeState(channel) }
            override fun onMessage(buffer: DataChannel.Buffer) {
                // Native code owns the buffer only for the duration of the callback.
                if (closed.get() || buffer.binary || buffer.data.remaining() !in 1..MAX_MODE_BYTES) return
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                if (!bytes.all { it.toInt() in 32..126 }) return
                serial {
                    if (modeChannel === channel && modeOpen) notifyMain { modeMessage(bytes.decodeToString()) }
                }
            }
        })
        reportModeState(channel)
    }

    private fun releaseMode(channel: DataChannel) {
        releasePart { channel.close() }
        releasePart { channel.dispose() }
    }

    private inline fun releasePart(release: () -> Unit) {
        try {
            release()
        } catch (_: Exception) {
            // Native owners are independent. Continue releasing the rest of this call.
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        main.removeCallbacks(negotiationTimeout)
        videoRequested.set(false)
        worker.execute {
            // Cancel capture before disposing the network and then the owning factory. A broken
            // camera driver must not prevent the audio and remote peer resources from closing.
            standby?.dispose()
            standby = null
            restart.close()
            releasePart { microphone?.setEnabled(false) }
            stopVideo()
            val channel = synchronized(modeLock) {
                modeOpen = false
                modeChannel.also { modeChannel = null }
            }
            if (channel != null) {
                releasePart { channel.unregisterObserver() }
                releaseMode(channel)
            }
            releasePart { peer?.dispose() }
            releasePart { localVideo?.dispose() }
            releasePart { videoSource?.dispose() }
            releasePart { microphone?.dispose() }
            releasePart { audioSource?.dispose() }
            releasePart { factory?.dispose() }
            releasePart { audio?.release() }
            queued.clear()
        }
    }

    private abstract inner class Sdp : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(message: String) = notifyMain { failed(R.string.rtc_connection_failed) }
        override fun onSetFailure(message: String) = notifyMain { failed(R.string.rtc_connection_failed) }
    }

    private var activeObserver = MediaObserver()
    private var standby: Replacement? = null

    /** Keep the existing ADM, camera and user consent while negotiating a different
     * authenticated remote device. Only the provisional link is discarded on timeout. */
    fun prepareReplacement(turn: RinloTurn?, offer: String, onAnswer: (String) -> Unit,
        onIce: (IceCandidate) -> Unit, onReady: () -> Unit, fail: () -> Unit) = serial {
        if (standby != null || !validRtcDescription(offer, videoRequested.get())) {
            main.post { fail() }
            return@serial
        }
        val link = Replacement(onAnswer, onIce, onReady, fail)
        standby = link
        link.open(turn, offer)
    }

    fun replacementIce(candidate: IceCandidate) = serial { standby?.ice(candidate) }

    fun resolveReplacement(commit: Boolean) = serial {
        val link = standby ?: return@serial
        standby = null
        val next = link.pc
        if (!commit || next == null || next.connectionState() != PeerConnection.PeerConnectionState.CONNECTED) {
            link.dispose()
            if (commit) notifyMain { failed(R.string.rtc_connection_failed) }
            return@serial
        }
        activeObserver = link.observer
        main.removeCallbacks(negotiationTimeout)
        restart.close()
        restart = newRestart()
        val channel = synchronized(modeLock) { modeOpen = false; modeChannel.also { modeChannel = null } }
        if (channel != null) {
            releasePart { channel.unregisterObserver() }
            releaseMode(channel)
        }
        remoteVideo?.let { releasePart { it.removeSink(remote) } }
        remoteVideo = null
        releasePart { peer?.dispose() }
        peer = next
        if (videoRequested.get()) attachReceiver(next)
        exchange = Exchange.IDLE
        initiator = false
        supportsMode = modeSwitching
        requestedMode = false
        supportsRestart = false
        remoteReady = true
        published = true
        included = emptySet()
        gathering.clear()
        queued.clear()
    }

    private inner class Replacement(
        val answer: (String) -> Unit, val candidate: (IceCandidate) -> Unit,
        val ready: () -> Unit, private val fail: () -> Unit,
    ) {
        val observer = MediaObserver()
        var pc: PeerConnection? = null
        private var described = false
        private val early = ArrayList<IceCandidate>()
        fun failed() { main.post { if (!closed.get()) fail() } }
        private fun attempt(block: () -> Unit) {
            if (standby === this) try { block() } catch (_: Exception) { failed() }
        }
        private fun callback(done: (SessionDescription?) -> Unit) = object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) = serial { attempt { done(description) } }
            override fun onSetSuccess() = serial { attempt { done(null) } }
            override fun onCreateFailure(message: String) = failed()
            override fun onSetFailure(message: String) = failed()
        }
        fun open(turn: RinloTurn?, offer: String) = attempt {
            val next = checkNotNull(factory?.createPeerConnection(configuration(turn), observer))
            pc = next
            checkNotNull(next.addTrack(checkNotNull(microphone), streamIds))
            if (videoRequested.get()) checkNotNull(next.addTrack(checkNotNull(localVideo), streamIds))
            next.setRemoteDescription(callback {
                described = true
                early.forEach { ice(it) }
                early.clear()
                next.createAnswer(callback { result ->
                    val description = checkNotNull(result)
                    next.setLocalDescription(callback {
                        val sdp = description.description.withSessionAttribute(MODE_CAPABILITY)
                        main.post { if (!closed.get()) answer(sdp) }
                    }, description)
                }, MediaConstraints())
            }, SessionDescription(SessionDescription.Type.OFFER, offer))
        }
        fun ice(candidate: IceCandidate) = attempt {
            if (described) pc?.addIceCandidate(candidate) else if (early.size < 128) early.add(candidate)
        }
        fun dispose() = releasePart { pc?.dispose() }
    }

    private inner class MediaObserver : PeerConnection.Observer {
        override fun onIceCandidate(ice: IceCandidate) = serial {
            if (activeObserver === this) candidate(ice)
            else standby?.takeIf { it.observer === this }?.let { link ->
                main.post { if (!closed.get()) link.candidate(ice) }
            }
        }
        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) = serial {
            if (activeObserver !== this) {
                val link = standby?.takeIf { it.observer === this } ?: return@serial
                when (state) {
                    PeerConnection.PeerConnectionState.CONNECTED -> main.post { if (!closed.get()) link.ready() }
                    PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED -> link.failed()
                    else -> Unit
                }
                return@serial
            }
            if (state == PeerConnection.PeerConnectionState.FAILED) {
                val pc = peer ?: return@serial
                if (pc.connectionState() != state) return@serial
                if (pc.iceConnectionState() == PeerConnection.IceConnectionState.FAILED) {
                    notifyMain { iceFailed() }
                    return@serial
                }
            }
            notifyMain { connection(state) }
        }
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) serial { if (activeObserver === this) publishLocal() }
        }
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = serial {
            if (activeObserver !== this) return@serial
            val withdrawn = candidates.mapTo(mutableSetOf()) { it.sdp }
            gathering.removeAll { it.sdp in withdrawn }
            // Continuous gathering may publish the same address again after Wi-Fi reconnects.
            included = included - withdrawn
            notifyMain { localCandidatesRemoved(withdrawn) }
        }
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onDataChannel(channel: DataChannel) {
            // A callback arriving during teardown still owns a native reference.
            worker.execute {
                if (closed.get() || activeObserver !== this || initiator || !supportsMode ||
                    exchange !in setOf(Exchange.APPLYING, Exchange.WAIT_CHANNEL) || channel.label() != MODE_LABEL
                ) releaseMode(channel)
                else try { bindMode(channel) } catch (_: RuntimeException) { abortNegotiation() }
            }
        }
        override fun onRenegotiationNeeded() = Unit
    }

    private fun cameraEvents(owner: RinloCaptureZoom) = object : CameraVideoCapturer.CameraEventsHandler {
        private fun failure() = serial {
            if (captureZoom !== owner || !videoRequested.get() || !streaming) return@serial
            if (modeOpen || !video) videoUnavailable() else notifyMain { failed(R.string.rtc_camera_failed) }
        }
        override fun onCameraError(message: String) = failure()
        override fun onCameraDisconnected() = failure()
        override fun onCameraFreezed(message: String) = failure()
        override fun onCameraOpening(name: String) {
            // Stock WebRTC capture (including Camera1) has no controllable Camera2 session.
            if (captureZoom === owner && camera !is RinloCamera2Capturer) owner.beginStockCamera(app, name)
        }
        override fun onFirstFrameAvailable() = Unit
        override fun onCameraClosed() = Unit
    }
    companion object {
        private const val MODE_LABEL = "rinlo-mode-v1"
        private const val MAX_MODE_BYTES = 256
        private val streamIds = listOf("rinlo")
        val worker = Executors.newSingleThreadExecutor { Thread(it, "RinloRtc") }
        private var initialized = false
        val egl: EglBase by lazy { EglBase.create() }

        // Both direct and group calls run on the same worker. Initialize native
        // WebRTC once and dispose the previous capture graph before opening a new one.
        fun initialize(app: Context) {
            if (!initialized) {
                // Keep SDP, addresses and ICE credentials out of Android's log buffer.
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(app)
                        .setInjectableLogger({ _, _, _ -> }, Logging.Severity.LS_ERROR)
                        .createInitializationOptions(),
                )
                initialized = true
            }
        }

        fun configuration(turn: RinloTurn?): PeerConnection.RTCConfiguration {
            val servers = turn?.uris.orEmpty().distinct().mapNotNull { uri ->
                when {
                    uri.startsWith("turn:") || uri.startsWith("turns:") -> PeerConnection.IceServer.builder(uri)
                        .setUsername(requireNotNull(turn).username).setPassword(turn.password).createIceServer()
                    uri.startsWith("stun:") || uri.startsWith("stuns:") -> PeerConnection.IceServer.builder(uri).createIceServer()
                    else -> null
                }
            }
            return PeerConnection.RTCConfiguration(servers).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            }
        }

        fun audioModule(app: Context, failure: () -> Unit): JavaAudioDeviceModule {
            val recordErrors = object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                override fun onWebRtcAudioRecordInitError(message: String) = failure()
                override fun onWebRtcAudioRecordStartError(code: JavaAudioDeviceModule.AudioRecordStartErrorCode, message: String) = failure()
                override fun onWebRtcAudioRecordError(message: String) = failure()
            }
            val playErrors = object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                override fun onWebRtcAudioTrackInitError(message: String) = failure()
                override fun onWebRtcAudioTrackStartError(code: JavaAudioDeviceModule.AudioTrackStartErrorCode, message: String) = failure()
                override fun onWebRtcAudioTrackError(message: String) = failure()
            }

            return JavaAudioDeviceModule.builder(app)
                .setEnableVolumeLogger(false)
                .setAudioRecordErrorCallback(recordErrors)
                .setAudioTrackErrorCallback(playErrors)
                .createAudioDeviceModule()
        }

    }
}

// A previous nominated route may remain in the stats after a handoff. Measure
// the actual selected pair, falling back to nomination only on older reports.
internal class RtcNetworkSample {
    private var lastReceived = 0L
    private var lastLost = 0L

    fun isPoor(report: org.webrtc.RTCStatsReport): Boolean {
        val stats = report.statsMap.values
        val selected = stats.filter { it.type == "transport" }
            .mapNotNull { it.members["selectedCandidatePairId"] as? String }.toSet()
        var received = 0L
        var lost = 0L
        var delaySeconds = 0.0
        for (stat in stats) {
            val values = stat.members
            if (stat.type == "inbound-rtp") {
                received += (values["packetsReceived"] as? Number)?.toLong() ?: 0L
                lost += (values["packetsLost"] as? Number)?.toLong() ?: 0L
            } else if (stat.type == "candidate-pair" && values["state"] == "succeeded" &&
                (stat.id in selected || selected.isEmpty() && values["nominated"] == true)
            ) {
                delaySeconds = maxOf(delaySeconds, (values["currentRoundTripTime"] as? Number)?.toDouble() ?: 0.0)
            }
        }
        val poor = isCallQualityPoor(received - lastReceived, lost - lastLost, delaySeconds)
        lastLost = lost
        lastReceived = received
        return poor
    }
}

internal fun isCallQualityPoor(received: Long, lost: Long, rttSeconds: Double): Boolean =
    rttSeconds >= 0.65 || (received >= 0L && lost >= 3L && received + lost >= 20L && lost.toDouble() / (received + lost) >= 0.06)

private const val MODE_CAPABILITY = "a=x-rinlo-mode:1"
private val DATA_SECTION = Regex("""m=application [0-9]{1,5} UDP/DTLS/SCTP webrtc-datachannel""")

private fun String.advertisesMode() = lineSequence().takeWhile { !it.startsWith("m=") }.any { it == MODE_CAPABILITY }

internal fun validRtcDescription(sdp: String, video: Boolean): Boolean =
    validDescription(sdp, video, negotiate = false)

internal fun validModeDescription(sdp: String): Boolean =
    validDescription(sdp, video = true, negotiate = true)

private fun validDescription(sdp: String, video: Boolean, negotiate: Boolean): Boolean {
    if (sdp.length !in 64..30_000 || !sdp.startsWith("v=0") || '\u0000' in sdp ||
        sdp.encodeToByteArray().size > 30_000) return false
    val lines = sdp.lines()
    val media = lines.filter { it.startsWith("m=") }
    val channels = media.filter { it.startsWith("m=application ") }
    if (channels.size != (if (negotiate) 1 else 0) || channels.any { !it.matches(DATA_SECTION) }) return false
    val streams = media - channels.toSet()
    if (streams.size != (if (video) 2 else 1) ||
        streams.count { it.startsWith("m=audio ") } != 1 ||
        streams.any { it.startsWith("m=video ") } != video ||
        streams.any { it.split(' ').getOrNull(2) != "UDP/TLS/RTP/SAVPF" } ||
        lines.none { it.startsWith("a=fingerprint:sha-256 ", ignoreCase = true) }) return false
    if (lines.count { it == MODE_CAPABILITY } > 1 || lines.indexOf(MODE_CAPABILITY) > lines.indexOf(media.first())) return false
    return !negotiate || (media.first().startsWith("m=audio ") && !media.first().startsWith("m=audio 0 ") &&
        media.none { line -> line.split(' ').getOrNull(1) == "0" &&
            lines.drop(lines.indexOf(line) + 1).takeWhile { !it.startsWith("m=") }.none { it == "a=bundle-only" } })
}

private fun sameTransport(previous: String?, update: String): Boolean {
    // This exchange must never replace the existing certificate or restart audio ICE.
    fun String.auth() = lineSequence().filter {
        it.startsWith("a=fingerprint:") || it.startsWith("a=ice-ufrag:") || it.startsWith("a=ice-pwd:")
    }.toSet()
    return previous != null && previous.auth() == update.auth()
}
