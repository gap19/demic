package io.github.gap19.demic.ui.reader

import android.graphics.Bitmap
import android.graphics.ColorMatrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import io.github.gap19.demic.data.PaperTheme
import kotlin.random.Random

/**
 * Renders the subtle monochrome paper-fiber grain and continuous warm amber overlay
 * shared across both reflowable reading and the synchronized original PDF mirror.
 */
@Composable
fun PaperLightOverlay(
    warmthLevel: Float,
    paperGrainLevel: Float,
    modifier: Modifier = Modifier
) {
    val grainBrush = remember {
        val tile = buildMonochromeGrainTile(128)
        ShaderBrush(ImageShader(tile.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        if (paperGrainLevel > 0.002f) {
            drawRect(brush = grainBrush, alpha = paperGrainLevel.coerceIn(0f, 0.09f))
        }
        if (warmthLevel > 0.01f) {
            // Subtle amber veil that reduces short-wavelength glare without muddying contrast
            val amberAlpha = (warmthLevel.coerceIn(0f, 1f) * 0.24f)
            drawRect(color = Color(0xFFFFA838), alpha = amberAlpha)
        }
    }
}

private fun buildMonochromeGrainTile(size: Int): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val rng = Random(20260419)
    val pixels = IntArray(size * size)
    for (i in pixels.indices) {
        val v = rng.nextInt(105, 165)
        val alpha = rng.nextInt(90, 210)
        pixels[i] = (alpha shl 24) or (v shl 16) or (v shl 8) or v
    }
    bmp.setPixels(pixels, 0, size, 0, 0, size, size)
    return bmp
}

/**
 * Produces a ColorMatrix mapping a standard white-background original PDF page
 * onto the active paper theme (Cream, Classic Sepia, Matte E-Ink, OLED Night, or White).
 */
fun buildPdfPaperColorMatrix(theme: PaperTheme): ColorMatrix {
    return when (theme) {
        PaperTheme.CREAM -> ColorMatrix(
            floatArrayOf(
                0.965f, 0f, 0f, 0f, 0f,
                0f, 0.937f, 0f, 0f, 0f,
                0f, 0f, 0.886f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        PaperTheme.SEPIA -> ColorMatrix(
            floatArrayOf(
                0.918f, 0f, 0f, 0f, 0f,
                0f, 0.859f, 0f, 0f, 0f,
                0f, 0f, 0.761f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        PaperTheme.EINK -> ColorMatrix(
            floatArrayOf(
                0.918f, 0f, 0f, 0f, 0f,
                0f, 0.918f, 0f, 0f, 0f,
                0f, 0f, 0.902f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        PaperTheme.NIGHT -> ColorMatrix(
            floatArrayOf(
                -0.82f, 0f, 0f, 0f, 224f,
                0f, -0.80f, 0f, 0f, 214f,
                0f, 0f, -0.76f, 0f, 198f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        PaperTheme.WHITE -> ColorMatrix()
    }
}
