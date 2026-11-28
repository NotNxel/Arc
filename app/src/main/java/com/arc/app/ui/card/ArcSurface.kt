package com.arc.app.ui.card

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.arc.app.overlay.FrostMode
import com.arc.app.ui.theme.ArcColors
import kotlinx.coroutines.delay
import kotlin.random.Random

/**
 * The card's background slab. Always a full rectangle (never clipped to rounded corners) so
 * nothing underneath can leak at the corners.
 *
 *  - SOLID: matte charcoal.
 *  - WINDOW_BLUR: the window itself blurs the app behind it (FLAG_BLUR_BEHIND); we only tint.
 *  - CONTEXT: a sampled crop of the app window, blurred here with RenderEffect (Modifier.blur).
 *  - SYNTHETIC: a slow procedural light field, blurred with RenderEffect.
 *
 * Every frosted mode gets a procedural film grain on top. [underlay] is used by the dashboard
 * preview to frost real composable content.
 */
@Composable
fun ArcSurface(
    frost: FrostMode,
    backdrop: Bitmap?,
    modifier: Modifier = Modifier,
    underlay: (@Composable () -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val blurAvailable = Build.VERSION.SDK_INT >= 31
    Box(modifier) {
        when {
            frost == FrostMode.SOLID ->
                Box(Modifier.fillMaxSize().background(ArcColors.Base))

            underlay != null -> {
                Box(Modifier.fillMaxSize().blur(28.dp, BlurredEdgeTreatment.Rectangle)) { underlay() }
                Tint(if (blurAvailable) 0.52f else 0.86f)
            }

            frost == FrostMode.WINDOW_BLUR -> Tint(0.50f)

            frost == FrostMode.CONTEXT && backdrop != null -> {
                val image: ImageBitmap = remember(backdrop) { backdrop.asImageBitmap() }
                Image(
                    bitmap = image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Low,
                    modifier = Modifier.fillMaxSize().blur(24.dp, BlurredEdgeTreatment.Rectangle),
                )
                Tint(0.58f)
            }

            else -> {
                SyntheticFrost(Modifier.fillMaxSize())
                Tint(0.40f)
            }
        }
        if (frost != FrostMode.SOLID) FilmGrain(Modifier.fillMaxSize())
        content()
    }
}

@Composable
private fun Tint(alpha: Float) {
    Box(Modifier.fillMaxSize().background(ArcColors.Base.copy(alpha = alpha)))
}

/**
 * Three soft grey light pools drifting slowly behind "glass". Opaque base, so nothing leaks.
 * The drift steps ~8 times a second: re-blurring every frame would cost a full-window blur
 * pass per frame for motion nobody can see.
 */
@Composable
private fun SyntheticFrost(modifier: Modifier) {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(125L)
            tick++
        }
    }
    Canvas(modifier.background(ArcColors.Raised).blur(36.dp, BlurredEdgeTreatment.Rectangle)) {
        val phase = (tick % DRIFT_STEPS).toFloat() / DRIFT_STEPS
        val drift = if (phase < 0.5f) phase * 2f else 2f - phase * 2f // triangle wave 0..1..0
        val w = size.width
        val h = size.height
        fun pool(cx: Float, cy: Float, r: Float, c: Color) = drawCircle(
            brush = Brush.radialGradient(listOf(c, Color.Transparent), center = Offset(cx, cy), radius = r),
            radius = r,
            center = Offset(cx, cy),
        )
        pool(w * (0.20f + 0.25f * drift), h * 0.30f, w * 0.55f, Color(0x33FFFFFF))
        pool(w * (0.85f - 0.30f * drift), h * (0.65f + 0.10f * drift), w * 0.50f, Color(0x22D4D4D8))
        pool(w * 0.55f, h * (0.95f - 0.25f * drift), w * 0.40f, Color(0x1AFFFFFF))
    }
}

/** Procedural monochrome grain, re-shuffled ~12 times a second by offsetting a tiled shader. */
@Composable
fun FilmGrain(modifier: Modifier = Modifier, alpha: Float = 0.075f) {
    val tile = remember { grainTile(GRAIN_TILE_PX) }
    val brush = remember(tile) { ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated)) }
    var seed by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(83L)
            seed++
        }
    }
    Canvas(modifier.graphicsLayer()) {
        val s = seed // draw-phase read only
        val ox = ((s * 37) % GRAIN_TILE_PX).toFloat()
        val oy = ((s * 71) % GRAIN_TILE_PX).toFloat()
        clipRect {
            translate(-ox, -oy) {
                drawRect(
                    brush = brush,
                    size = Size(size.width + GRAIN_TILE_PX, size.height + GRAIN_TILE_PX),
                    alpha = alpha,
                )
            }
        }
    }
}

private const val GRAIN_TILE_PX = 128
private const val DRIFT_STEPS = 224 // 28 s round trip at 8 steps per second

private fun grainTile(px: Int): ImageBitmap {
    val rnd = Random(0x41_52_43) // "ARC": deterministic grain, identical across windows
    val pixels = IntArray(px * px) {
        val v = rnd.nextInt(256)
        (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    }
    return Bitmap.createBitmap(pixels, px, px, Bitmap.Config.ARGB_8888).asImageBitmap()
}
