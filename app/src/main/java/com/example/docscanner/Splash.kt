package com.example.docscanner

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.graphicsLayer
import com.example.docscanner.ui.theme.Pal
import kotlinx.coroutines.delay

/** Launch animation (~1.5 s): the page outline draws itself, a scan line passes, the name appears. Once per launch. */
@Composable
fun SplashGate(content: @Composable () -> Unit) {
    var showSplash by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        if (showSplash) {
            delay(1650)
            showSplash = false
        }
    }
    Box(Modifier.fillMaxSize().background(Pal.bg)) {
        if (!showSplash) content()
        AnimatedVisibility(visible = showSplash, exit = fadeOut(tween(300))) {
            SplashContent()
        }
    }
}

@Composable
private fun SplashContent() {
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) { t.animateTo(1f, tween(1450, easing = LinearEasing)) }
    val draw = FastOutSlowInEasing.transform((t.value / 0.45f).coerceIn(0f, 1f))
    val sweep = FastOutSlowInEasing.transform(((t.value - 0.30f) / 0.40f).coerceIn(0f, 1f))
    val nameA = ((t.value - 0.60f) / 0.25f).coerceIn(0f, 1f)
    val tagA = ((t.value - 0.75f) / 0.25f).coerceIn(0f, 1f)
    val ink = Pal.text

    Column(
        Modifier.fillMaxSize().background(Pal.bg),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Canvas(Modifier.size(104.dp, 134.dp)) {
            val w = size.width
            val h = size.height
            val fold = 28.dp.toPx()
            val sw = 2.5.dp.toPx()
            val outline = Path().apply {
                moveTo(0f, 0f); lineTo(w - fold, 0f); lineTo(w, fold); lineTo(w, h); lineTo(0f, h); close()
            }
            val pm = PathMeasure().apply { setPath(outline, false) }
            val seg = Path()
            pm.getSegment(0f, pm.length * draw, seg, true)
            drawPath(seg, ink, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            if (draw >= 1f) {
                val f = Path().apply { moveTo(w - fold, 0f); lineTo(w - fold, fold); lineTo(w, fold) }
                drawPath(f, ink, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            val sy = h * 0.14f + h * 0.72f * sweep
            // text lines appear as the scan line passes them
            val ys = floatArrayOf(0.30f, 0.42f)
            val ws = floatArrayOf(0.46f, 0.56f)
            for (i in ys.indices) {
                val y = h * ys[i]
                if (sy > y && sweep > 0f) {
                    val k = ((sy - y) / (h * 0.08f)).coerceIn(0f, 1f)
                    drawLine(ink, Offset(w * 0.2f, y), Offset(w * 0.2f + w * ws[i] * k, y), sw, StrokeCap.Round)
                }
            }
            if (sweep > 0f && sweep < 1f) {
                drawLine(ink, Offset(-10.dp.toPx(), sy), Offset(w + 10.dp.toPx(), sy), 3.dp.toPx(), StrokeCap.Round)
            }
        }
        Spacer(Modifier.height(34.dp))
        Text(
            "NPC DOCS", color = ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 6.sp,
            modifier = Modifier.alpha(nameA).graphicsLayer { translationY = (1f - nameA) * 10f }
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "Scan it. Read it. Share it.", color = Pal.textLo, fontSize = 12.sp, letterSpacing = 1.sp,
            modifier = Modifier.alpha(tagA)
        )
    }
}
