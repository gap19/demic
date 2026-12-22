package io.github.gap19.demic.ui.reader

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.gap19.demic.R
import io.github.gap19.demic.data.ReaderPreferences
import io.github.gap19.demic.pdf.PdfPageRenderSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun OriginalPdfMirrorView(
    pdfFile: File,
    initialPageIndex: Int,
    pageCount: Int,
    preferences: ReaderPreferences,
    onCloseToReflow: (selectedPageIndex: Int) -> Unit
) {
    var currentPage by remember(initialPageIndex) { mutableIntStateOf(initialPageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var scale by remember(currentPage) { mutableFloatStateOf(1f) }
    var offset by remember(currentPage) { mutableStateOf(Offset.Zero) }

    val paperBg = Color(preferences.paperTheme.bgHex)
    val paperFg = Color(preferences.paperTheme.fgHex)
    val colorMatrix = remember(preferences.paperTheme) {
        ColorMatrix(buildPdfPaperColorMatrix(preferences.paperTheme).array)
    }

    val renderSession = remember(pdfFile.absolutePath) {
        if (pdfFile.isFile) PdfPageRenderSession(pdfFile) else null
    }

    BackHandler {
        onCloseToReflow(currentPage)
    }

    DisposableEffect(renderSession) {
        onDispose {
            renderSession?.close()
        }
    }

    LaunchedEffect(renderSession, currentPage) {
        isLoading = true
        val rendered = withContext(Dispatchers.IO) {
            renderSession?.renderPage(currentPage, 1600)
        }
        bitmap = rendered
        isLoading = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(paperBg)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = { onCloseToReflow(currentPage) }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = paperFg
                )
            }
            Text(
                text = stringResource(R.string.original_pdf_page_indicator, currentPage + 1, pageCount.coerceAtLeast(1)),
                style = MaterialTheme.typography.titleSmall,
                color = paperFg
            )
            TextButton(onClick = { onCloseToReflow(currentPage) }) {
                Text(
                    text = stringResource(R.string.reader_return_reflow),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(preferences.paperTheme.accentHex)
                )
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = paperFg.copy(alpha = 0.14f))

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(currentPage) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 4.5f)
                        scale = nextScale
                        offset = if (nextScale <= 1.02f) Offset.Zero else offset + pan
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val bmp = bitmap
            if (isLoading || bmp == null) {
                CircularProgressIndicator(color = paperFg, strokeWidth = 1.5.dp)
            } else {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = stringResource(R.string.reader_original_pdf),
                    contentScale = ContentScale.Fit,
                    colorFilter = ColorFilter.colorMatrix(colorMatrix),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(6.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                )
            }
            PaperLightOverlay(
                warmthLevel = preferences.warmthLevel,
                paperGrainLevel = preferences.paperGrainLevel
            )
        }

        HorizontalDivider(thickness = 0.5.dp, color = paperFg.copy(alpha = 0.14f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = { if (currentPage > 0) currentPage-- },
                enabled = currentPage > 0
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.reader_chapter_prev),
                    tint = if (currentPage > 0) paperFg else paperFg.copy(alpha = 0.3f)
                )
            }
            Text(
                text = "${currentPage + 1} / ${pageCount.coerceAtLeast(1)}",
                style = MaterialTheme.typography.bodySmall,
                color = paperFg.copy(alpha = 0.75f)
            )
            IconButton(
                onClick = { if (currentPage + 1 < pageCount) currentPage++ },
                enabled = currentPage + 1 < pageCount
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.reader_chapter_next),
                    tint = if (currentPage + 1 < pageCount) paperFg else paperFg.copy(alpha = 0.3f)
                )
            }
        }
    }
}
