package io.github.kangqiovo.rinlo.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import io.github.kangqiovo.rinlo.ui.resources.*
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
internal actual fun FriendQrCloseButton(onDismiss: () -> Unit, modifier: Modifier) {
    IconButton(
        onClick = onDismiss, minWidth = 48.dp, minHeight = 48.dp,
        modifier = modifier.labelIconAction(stringResource(Res.string.dismiss), true, action = onDismiss),
    ) {
        Icon(rememberSymbolPainter(MiuixIcons.Symbol.Close1), null, Modifier.size(20.dp), LocalRinloColors.current.muted)
    }
}

@Composable
internal actual fun FriendQrImage(uid: String, payload: String, label: String, hint: String) {
    val grid = remember(payload) {
        QRCodeWriter().encode(
            payload, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
        )
    }
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val description = stringResource(Res.string.friend_qr_image, uid)
    val success = stringResource(Res.string.friend_qr_saved)
    val failure = stringResource(Res.string.friend_qr_save_failed)
    var saving by remember(uid) { mutableStateOf(false) }
    val save: () -> Unit = {
        if (!saving) {
            saving = true
            scope.launch {
                try {
                    val message = try {
                        saveFriendQr(context, uid, grid, label)
                        success
                    } catch (_: Exception) {
                        ensureActive()
                        failure
                    }
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                } finally {
                    saving = false
                }
            }
        }
    }
    val height = LocalWindowInfo.current.containerSize.height
    val maxSide = with(LocalDensity.current) {
        (height.toDp() - 190.dp * fontScale.coerceAtLeast(1f)).coerceIn(132.dp, 248.dp)
    }
    Canvas(
        Modifier.widthIn(max = maxSide).fillMaxWidth().aspectRatio(1f)
            .semantics {
                contentDescription = description
                role = Role.Image
                onLongClick(label = hint) { save(); true }
            }
            .pointerInput(uid, label, success, failure) { detectTapGestures(onLongPress = { save() }) },
    ) {
        drawIntoCanvas { grid.drawCode(it.nativeCanvas, size.minDimension.toInt()) }
    }
}

// Draw the quiet zone and modules at integer pixel boundaries, without scaling a screenshot.
private fun BitMatrix.drawCode(canvas: AndroidCanvas, side: Int) {
    val module = side / width
    val inset = (side - module * width) / 2
    val paint = Paint().apply { color = Color.WHITE }
    canvas.drawRect(0f, 0f, side.toFloat(), side.toFloat(), paint)
    paint.color = Color.BLACK
    for (row in 0 until height) {
        for (column in 0 until width) {
            if (!get(column, row)) continue
            val left = (inset + column * module).toFloat()
            val top = (inset + row * module).toFloat()
            canvas.drawRect(left, top, left + module, top + module, paint)
        }
    }
}

private suspend fun saveFriendQr(context: Context, uid: String, grid: BitMatrix, label: String) = withContext(Dispatchers.IO) {
    val side = grid.width * (1152 / grid.width)
    val footer = side / 8
    val bitmap = Bitmap.createBitmap(side, side + footer, Bitmap.Config.ARGB_8888)
    try {
        val canvas = AndroidCanvas(bitmap)
        canvas.drawColor(Color.WHITE)
        grid.drawCode(canvas, side)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = side * 0.052f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val baseline = side + (footer - paint.descent() - paint.ascent()) / 2f
        canvas.drawText(label, side / 2f, baseline, paint)
        ensureActive()
        val resolver = context.contentResolver
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, "Rinlo-Friend-$uid-${UUID.randomUUID()}.png")
            put(MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Rinlo")
            put(MediaColumns.MIME_TYPE, "image/png")
            put(MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(images, values))
        var published = false
        try {
            checkNotNull(resolver.openOutputStream(uri, "w")).use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            ensureActive()
            val publish = ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, publish, null, null) == 1)
            published = true
        } finally {
            if (!published) runCatching { resolver.delete(uri, null, null) }
        }
    } finally {
        bitmap.recycle()
    }
}
