package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.announcement_close
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun CelebrationPreview(seconds: Int, text: String, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0xff070e23))) {
        if (pageMotionAllowed()) NewYearFireworks(seconds)
        val size = when (text.length) { in 1..5 -> 56; in 6..12 -> 34; else -> 24 }
        AppText(text, Modifier.align(Alignment.Center).safeDrawingPadding().padding(24.dp),
            color = Color(0xffffe8bb), style = TextStyle(fontSize = size.sp, textAlign = TextAlign.Center,
                fontWeight = FontWeight.Light, letterSpacing = if (size == 56) 5.sp else 1.sp))
        AppButton(stringResource(Res.string.announcement_close), onClose,
            Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(24.dp))
    }
}

private val celebrationColors = listOf(
    Color(0xffffcc76), Color(0xfffc8496), Color(0xff6addf5), Color(0xffb795ff), Color(0xffffe4aa),
)
private data class StarRay(val direction: Offset, val speed: Float, val trail: Float)
private val starRays = List(72) { index ->
    val angle = (index % 36 + (if (index >= 36) .5f else 0f)) * PI.toFloat() / 18f
    StarRay(Offset(cos(angle), sin(angle)), (if (index >= 36) .58f else .96f) +
        (index * 7 % 11) * .009f, .049f + (index % 4) * .014f)
}

/** One finite drawing clock. The visible particle count is independent of the configured duration. */
@Composable
internal fun NewYearFireworks(seconds: Int) {
    val duration = seconds.coerceIn(1, 300)
    val elapsed = remember(duration) { Animatable(0f) }
    LaunchedEffect(duration) { elapsed.animateTo(duration.toFloat(), tween(duration * 1_000, easing = LinearEasing)) }
    Canvas(Modifier.fillMaxSize()) {
        val time = elapsed.value
        if (time >= duration) return@Canvas
        val fade = minOf(1f, time * 4f, (duration - time) * 2.4f)
        val unit = size.minDimension
        // Short gold trails arc through the spaces between the larger shells.
        repeat(49) { i ->
            val fraction = (i * .618034f + time * (.095f + (i % 5) * .018f)) % 1f
            val x = size.width * ((i * .414214f) % 1f) + unit * .047f * sin(i + fraction * 6.28f)
            val p = Offset(x, size.height * fraction)
            val alpha = fade * (.34f + .16f * sin(time * 4f + i)) * sin(fraction * PI.toFloat())
            val color = celebrationColors[i % 5].copy(alpha = alpha.coerceIn(0f, 1f))
            if (i % 7 == 0) drawLine(color, p, p + Offset(-.023f, .039f) * unit, 1.25.dp.toPx(), StrokeCap.Round)
            else drawCircle(color, (if (i % 3 == 0) 1.75.dp else 1.dp).toPx(), p)
        }
        val latest = (time / .67f).toInt()
        for (shell in (latest - 3).coerceAtLeast(0)..latest) {
            val x = if (shell % 2 == 0) .12f + (shell * 17 % 35) / 100f else .88f - (shell * 13 % 35) / 100f
            val target = Offset(size.width * x, size.height * (.12f + (shell * 31 % 69) / 100f))
            drawShell(shell, time - shell * .67f, target, fade)
        }
    }
}

private fun DrawScope.drawShell(index: Int, age: Float, center: Offset, intensity: Float) {
    val radius = size.minDimension * (.19f + (index % 4) * .035f)
    val tone = celebrationColors[index % celebrationColors.size]
    val rising = if (index == 0) .21f else .58f
    val t = age - rising
    if (t < 0) {
        val progress = (age / rising).coerceIn(0f, 1f)
        val path = Offset(size.minDimension * (if (index % 2 == 0) -.19f else .19f), size.height - center.y)
        val tip = center + path * ((1f - progress) * (1f - progress))
        drawLine(tone.copy(alpha = intensity * .58f), tip + path * .085f, tip, 1.3.dp.toPx(), StrokeCap.Round)
        drawCircle(Color(0xfffff0d1).copy(alpha = intensity), 2.5.dp.toPx(), tip)
        return
    }
    if (t >= 1.95f) return
    val light = intensity * (1f - t / 1.95f)
    val glow = radius * (.45f + t * .6f)
    drawCircle(Brush.radialGradient(listOf(tone.copy(alpha = light * .19f), Color.Transparent), center, glow),
        glow, center)
    val spread = radius * t / (.35f + t)
    val willow = index % 3 == 2
    val gravity = radius * if (willow) .27f else .125f
    for ((i, ray) in starRays.withIndex()) {
        val before = (t - ray.trail * if (willow) 1.8f else 1f).coerceAtLeast(0f)
        val direction = ray.direction * (ray.speed * if (willow) .83f else 1f)
        val head = center + direction * spread + Offset(0f, gravity * t * t)
        val tail = center + direction * (radius * before / (.35f + before)) + Offset(0f, gravity * before * before)
        val color = if (i >= 36 || i % 6 == 0) Color(0xffffe8ab) else tone
        val sparkle = .73f + .26f * sin(t * 14f + i * 4f)
        drawLine(color.copy(alpha = light * sparkle), tail, head, 1.35.dp.toPx(), StrokeCap.Round)
        if (i % 3 == 0) drawCircle(color.copy(alpha = light), 1.55.dp.toPx(), head)
    }
}
