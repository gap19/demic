package io.github.gap19.demic.ui.reader

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.gap19.demic.R
import io.github.gap19.demic.data.ReaderPreferences
import io.github.gap19.demic.pdf.PdfPageRenderSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun OriginalPdfMirrorView(
    pdfFile: File,
    initialPageIndex: Int,
    pageCount: Int,
    preferences: ReaderPreferences,
    volumePageTurnEvents: SharedFlow<Int>,
    notice: String?,
    showReflowAction: Boolean,
    onCloseToReflow: (selectedPageIndex: Int) -> Unit
) {
    val lastPage = (pageCount - 1).coerceAtLeast(0)
    var currentPage by remember(initialPageIndex) { mutableIntStateOf(initialPageIndex.coerceIn(0, lastPage)) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    val zoom = rememberZoomPanState(currentPage)
    val highRes by remember(zoom) { derivedStateOf { zoom.scale >= 1.6f } }

    val paperBg = Color(preferences.paperTheme.bgHex)
    val paperFg = Color(preferences.paperTheme.fgHex)
    val colorMatrix = remember(preferences.paperTheme) { ColorMatrix(buildPdfPaperColorMatrix(preferences.paperTheme).array) }

    val screenWidthPx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() }
    val renderSession = remember(pdfFile.absolutePath) { if (pdfFile.isFile) PdfPageRenderSession(pdfFile) else null }
    val latestClose by rememberUpdatedState(onCloseToReflow)

    BackHandler { latestClose(currentPage) }

    DisposableEffect(renderSession) {
        onDispose { renderSession?.close() }
    }

    LaunchedEffect(volumePageTurnEvents, lastPage) {
        volumePageTurnEvents.collect { dir -> currentPage = (currentPage + dir).coerceIn(0, lastPage) }
    }

    LaunchedEffect(renderSession, currentPage, highRes) {
        val target = if (highRes) 2400 else (screenWidthPx * 1.5f).toInt().coerceIn(900, 2000)
        val rendered = withContext(Dispatchers.IO) {
            try { renderSession?.renderPage(currentPage, target) } catch (_: Exception) { null }
        }
        if (rendered != null) bitmap = rendered
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(paperBg)
            .blockUnderlyingTouches()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = { latestClose(currentPage) }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back), tint = paperFg)
            }
            Text(
                text = stringResource(R.string.original_pdf_page_indicator, currentPage + 1, pageCount.coerceAtLeast(1)),
                style = MaterialTheme.typography.titleSmall,
                color = paperFg
            )
            if (showReflowAction) {
                TextButton(onClick = { latestClose(currentPage) }) {
                    Text(
                        text = stringResource(R.string.reader_return_reflow),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(preferences.paperTheme.accentHex)
                    )
                }
            } else {
                Box(modifier = Modifier.padding(horizontal = 24.dp))
            }
        }
        if (!notice.isNullOrBlank()) {
            Text(
                text = notice,
                style = MaterialTheme.typography.bodySmall,
                color = paperFg.copy(alpha = 0.75f),
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
            )
        }
        HorizontalDivider(thickness = 0.5.dp, color = paperFg.copy(alpha = 0.14f))

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .zoomPan(zoom) { dir -> currentPage = (currentPage + dir).coerceIn(0, lastPage) },
            contentAlignment = Alignment.Center
        ) {
            val bmp = bitmap
            if (bmp == null) {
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
                            scaleX = zoom.scale
                            scaleY = zoom.scale
                            translationX = zoom.offset.x
                            translationY = zoom.offset.y
                        }
                )
            }
        }

        HorizontalDivider(thickness = 0.5.dp, color = paperFg.copy(alpha = 0.14f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = { if (currentPage > 0) currentPage-- }, enabled = currentPage > 0) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.reader_page_prev),
                    tint = if (currentPage > 0) paperFg else paperFg.copy(alpha = 0.3f)
                )
            }
            Text(
                text = "${currentPage + 1} / ${pageCount.coerceAtLeast(1)}",
                style = MaterialTheme.typography.bodySmall,
                color = paperFg.copy(alpha = 0.75f)
            )
            IconButton(onClick = { if (currentPage < lastPage) currentPage++ }, enabled = currentPage < lastPage) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.reader_page_next),
                    tint = if (currentPage < lastPage) paperFg else paperFg.copy(alpha = 0.3f)
                )
            }
        }
        }
        PaperLightOverlay(warmthLevel = preferences.warmthLevel, paperGrainLevel = preferences.paperGrainLevel)
    }
}
