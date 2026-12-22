package com.ziptv.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The logo: a play button split by a bolt, sending out a signal. Same outlines as build/logo.svg (512 units).
private fun path(d: String) = PathParser().parsePathString(d).toPath()
private val LEFT by lazy { path("M92.2 290.3L157.1 146.6L157.6 144.4L157.5 143.3L156.6 141.3L155.0 139.7L99.7 104.3L95.2 102.0L92.0 100.9L87.1 100.0L83.8 99.9L81.1 100.1L78.3 100.6L75.7 101.3L73.1 102.3L70.6 103.5L68.2 105.0L66.0 106.7L64.0 108.6L62.2 110.6L60.6 112.9L59.2 115.3L58.0 117.8L57.1 120.4L56.5 123.1L56.0 128.5L56.1 386.1L56.5 388.9L57.1 391.6L58.2 394.7L60.6 399.1L62.2 401.4L64.0 403.4L66.5 405.7L68.7 407.3L71.1 408.7L73.6 409.9L76.2 410.9L78.9 411.6L81.6 412.0L84.4 412.1L87.1 412.0L89.9 411.6L94.7 410.2L97.2 409.1L100.0 407.6L107.8 402.6L109.1 401.3L177.1 278.1L177.8 276.1L177.6 274.0L176.7 272.1L175.1 270.7L173.1 270.0L171.0 270.1Z") }
private val RIGHT by lazy { path("M239.9 223.1L169.7 350.7L169.0 352.8L169.2 355.0L170.3 356.9L172.1 358.3L173.1 358.7L175.3 358.7L177.4 358.0L301.2 278.5L303.4 276.6L305.3 274.6L307.4 271.9L308.8 269.4L310.1 266.8L311.0 264.2L312.0 259.1L312.2 256.3L312.0 252.9L311.6 250.1L310.9 247.3L308.8 242.6L307.4 240.1L305.7 237.8L303.4 235.4L301.2 233.5L188.6 161.2L187.7 160.8L185.7 160.4L183.6 160.8L181.9 161.9L180.7 163.6L147.2 237.6L146.9 238.7L146.9 240.9L147.7 242.9L148.4 243.8L149.3 244.5L151.4 245.3L153.6 245.2Z") }
private val WAVE1 by lazy { path("M329.0 162.9L332.9 172.2L337.9 186.5L340.7 196.2L344.2 210.9L345.9 220.8L347.7 235.8L348.5 251.0L348.5 261.0L348.1 271.1L347.2 281.2L345.9 291.2L343.1 306.0L340.7 315.8L336.3 330.3L332.9 339.8L326.0 356.2L325.4 358.6L325.2 361.0L325.3 363.4L325.7 365.8L326.4 368.2L327.4 370.4L328.7 372.4L330.2 374.3L332.0 376.0L334.0 377.4L336.1 378.6L338.4 379.4L340.8 380.0L343.2 380.2L345.6 380.1L348.1 379.7L350.4 379.0L352.6 378.0L354.7 376.7L356.6 375.2L358.2 373.4L359.6 371.4L360.8 369.3L365.3 358.9L369.6 348.0L373.4 336.9L376.8 325.3L379.5 314.3L381.7 302.8L383.5 291.2L384.8 279.6L385.6 267.9L385.9 256.2L385.6 244.5L384.9 232.8L383.6 221.2L381.7 209.2L379.5 197.7L375.2 181.1L371.7 169.9L367.5 158.5L360.8 142.7L359.6 140.6L358.2 138.6L356.6 136.8L354.7 135.3L352.6 134.0L350.4 133.0L348.1 132.3L345.6 131.9L343.2 131.8L340.8 132.0L338.4 132.6L336.1 133.4L334.0 134.6L332.0 136.0L330.2 137.7L328.7 139.6L327.4 141.6L326.4 143.8L325.7 146.2L325.3 148.6L325.2 151.0L325.4 153.4L326.0 155.8Z") }
private val WAVE2 by lazy { path("M384.6 116.6L391.3 130.3L394.4 137.3L400.0 151.4L404.9 165.9L409.1 180.5L412.6 195.4L415.3 210.4L417.2 225.5L418.4 240.8L418.7 256.0L418.6 263.6L418.4 271.2L417.2 286.5L415.3 301.6L414.0 309.1L411.0 324.0L407.1 338.8L404.9 346.1L400.0 360.6L394.4 374.7L391.3 381.7L388.0 388.6L379.8 404.5L379.1 406.9L378.7 409.3L378.6 411.7L378.9 414.1L379.4 416.5L380.3 418.8L381.4 420.9L382.8 422.9L384.5 424.7L386.4 426.3L388.4 427.5L390.6 428.6L393.0 429.3L395.4 429.7L397.8 429.8L400.2 429.5L402.6 429.0L404.9 428.1L407.0 427.0L409.0 425.6L410.8 423.9L412.4 422.0L413.7 420.0L421.6 404.8L428.7 389.2L435.0 373.3L440.6 357.0L445.3 340.6L449.0 324.3L452.1 307.5L453.3 298.5L455.0 281.9L455.6 272.9L456.0 256.2L455.6 239.1L454.2 221.5L452.1 205.0L450.7 196.6L447.2 179.3L445.2 171.0L440.6 155.0L434.9 138.3L428.7 122.8L425.0 114.6L417.7 99.6L413.7 92.0L412.4 90.0L410.8 88.1L409.0 86.4L407.0 85.0L404.9 83.9L402.6 83.0L400.2 82.5L397.8 82.2L395.4 82.3L393.0 82.7L390.6 83.4L388.4 84.5L386.4 85.7L384.5 87.3L382.8 89.1L381.4 91.1L380.3 93.2L379.4 95.5L378.9 97.9L378.6 100.3L378.7 102.7L379.1 105.1L379.8 107.5Z") }
// Small sizes: one wave, a wider bolt.
private val SMALL by lazy { listOf(
    path("M88.8 302.9L168.1 127.3L168.7 124.8L168.5 123.5L167.6 121.1L165.8 119.4L106.4 81.3L103.5 79.7L98.1 77.6L94.4 76.7L88.7 76.2L84.9 76.5L81.7 77.0L78.6 77.9L75.7 79.0L72.8 80.4L70.1 82.1L67.6 84.1L65.2 86.2L63.1 88.6L61.3 91.2L59.7 94.0L58.4 96.9L57.3 99.9L56.2 105.5L56.0 109.2L56.0 402.8L56.2 406.5L56.7 409.6L57.5 412.7L58.6 415.7L60.0 418.6L61.6 421.3L63.5 423.8L65.7 426.2L68.0 428.3L70.6 430.2L73.3 431.9L76.2 433.2L79.2 434.3L82.3 435.1L85.5 435.6L88.7 435.8L94.4 435.3L97.5 434.6L100.5 433.6L103.5 432.3L106.7 430.5L107.5 429.8L108.8 428.2L185.4 289.2L186.2 286.9L186.0 284.5L184.9 282.3L183.1 280.7L180.8 279.9L178.3 280.1Z"),
    path("M277.9 210.3L195.8 359.3L195.0 361.8L195.3 364.3L196.5 366.5L198.6 368.1L199.8 368.5L202.3 368.6L204.7 367.7L338.3 281.9L340.8 279.8L343.1 277.4L345.4 274.3L347.1 271.5L348.5 268.5L349.6 265.4L350.8 259.6L351.0 256.3L350.8 252.4L350.3 249.2L349.4 246.0L347.1 240.5L345.4 237.7L343.5 235.1L340.8 232.2L338.3 230.1L213.0 149.6L210.8 148.8L208.4 148.8L206.2 149.7L204.4 151.3L170.0 227.3L169.6 228.6L169.5 231.1L170.5 233.5L171.3 234.5L172.3 235.3L174.7 236.2L177.3 236.0Z"),
    path("M371.2 138.6L378.9 156.1L383.3 168.1L387.2 180.3L391.9 198.9L395.2 217.8L396.8 230.5L397.9 249.6L397.9 262.4L397.3 275.2L396.1 287.9L393.2 306.8L390.5 319.3L385.3 337.8L381.2 349.9L376.5 361.8L366.8 383.0L365.8 386.6L365.3 390.4L365.3 394.2L365.8 398.0L366.8 401.6L368.2 405.1L370.1 408.4L372.4 411.4L375.1 414.1L378.1 416.5L381.4 418.4L384.9 419.8L388.5 420.8L392.3 421.3L396.1 421.3L399.9 420.8L403.5 419.8L407.0 418.4L410.3 416.5L413.4 414.2L416.0 411.5L418.4 408.5L420.3 405.2L426.7 391.8L432.7 377.6L438.1 363.0L442.8 348.2L446.8 333.2L450.1 318.0L452.7 302.7L454.5 287.3L455.6 271.9L456.0 256.3L455.7 240.8L454.6 225.3L452.7 209.3L450.1 194.0L446.8 178.8L443.0 164.4L440.8 157.0L435.5 141.7L430.1 127.9L427.0 120.8L420.3 106.8L418.4 103.5L416.0 100.5L413.4 97.8L410.3 95.5L407.0 93.6L403.5 92.2L399.9 91.2L396.1 90.7L392.3 90.7L388.5 91.2L384.9 92.2L381.4 93.6L378.1 95.5L375.1 97.9L372.4 100.6L370.1 103.6L368.2 106.9L366.8 110.4L365.8 114.0L365.3 117.8L365.3 121.6L365.8 125.4L366.8 129.0L368.2 132.5Z")) }
private val BLUE = Brush.linearGradient(listOf(Color(0xFF3B82F6), Color(0xFF06B6D4)), Offset(60f, 90f), Offset(300f, 420f))
private val TIP = Color(0xFF67E8F9)
private val NEAR = Color(0xFF22D3EE)
private val FAR = Color(0xFF0E8FB0)

/** The still logo, for headers. */
@Composable
fun LogoMark(size: Dp) = Canvas(Modifier.size(size)) {
    scale(this.size.width / 512f, Offset.Zero) {
        drawPath(SMALL[0], BLUE); drawPath(SMALL[1], TIP); drawPath(SMALL[2], NEAR)
    }
}

/** Seconds into the opening animation. Shared: the startup, loading and sync screens follow each other and it plays on. */
private val clock = mutableFloatStateOf(0f)
private var lastFrame = 0L
private var firstFrame = 0L
/** It has played once since the app started. */
internal var introDone by mutableStateOf(false); private set

/** The halves shoot together, the bolt flashes, the signal goes out and keeps pulsing while the app loads. */
@Composable
internal fun LogoIntro(size: Dp = 132.dp, wordmark: Int = 30) {
    LaunchedEffect(Unit) {
        while (true) withFrameNanos { now ->
            val gap = (now - lastFrame) / 1e9f
            if (firstFrame == 0L) firstFrame = now
            lastFrame = now
            // A second away: a new start. A slow frame (the app is busy starting) must not skip the animation.
            clock.floatValue = if (gap !in 0f..1f) 0f else clock.floatValue + gap.coerceAtMost(0.05f)
            if (clock.floatValue >= 1.1f || now - firstFrame > 2_000_000_000) introDone = true
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.size(size).drawBehind { scale(this.size.width / 512f, Offset.Zero) { intro(clock.floatValue) } })
        Box(Modifier.padding(top = 10.dp).graphicsLayerAlpha { step(clock.floatValue, 0.45f, 0.35f) }) { Wordmark(wordmark) }
    }
}

private fun Modifier.graphicsLayerAlpha(alpha: () -> Float) = this.then(Modifier.graphicsLayer { this.alpha = alpha(); translationY = (1 - alpha()) * 12.dp.toPx() })

/** 0..1 from [start] over [length] seconds, fast first. */
internal fun step(t: Float, start: Float, length: Float): Float { val x = ((t - start) / length).coerceIn(0f, 1f); return 1 - (1 - x) * (1 - x) * (1 - x) }

private fun DrawScope.intro(t: Float) {
    val join = step(t, 0f, 0.45f)
    val away = 1 - join
    translate(-260 * away, 150 * away) { drawPath(LEFT, BLUE, alpha = join) }
    translate(260 * away, -150 * away) { drawPath(RIGHT, TIP, alpha = join) }
    val flash = if (t < 0.3f) 0f else (1 - (t - 0.3f) / 0.45f).coerceAtLeast(0f)
    if (flash > 0) { drawPath(LEFT, Color.White, alpha = flash * 0.8f); drawPath(RIGHT, Color.White, alpha = flash * 0.8f) }
    wave(WAVE1, NEAR, t, 0.4f); wave(WAVE2, FAR, t, 0.52f)
}

private fun DrawScope.wave(p: Path, color: Color, t: Float, start: Float) {
    val out = step(t, start, 0.35f)
    if (out == 0f) return
    val pulse = if (t < 1.2f) 0f else (kotlin.math.sin((t - 1.2f) * 4.2f - (start - 0.4f) * 8f) * 0.5f + 0.5f) * step(t, 1.2f, 0.6f)
    withTransform({ scale(0.55f + 0.45f * out, Offset(117f, 256f)) }) { drawPath(p, color, alpha = out * (1 - 0.6f * pulse)) }
}
