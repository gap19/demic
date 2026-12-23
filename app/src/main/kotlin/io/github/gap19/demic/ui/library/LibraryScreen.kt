package io.github.gap19.demic.ui.library

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.gap19.demic.R
import io.github.gap19.demic.core.model.ReflowProfile
import io.github.gap19.demic.data.ArticleEntity
import io.github.gap19.demic.data.ImportProgressState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

enum class LibraryFilter {
    ALL, READING, UNREAD, COMPLETED
}

@Composable
fun LibraryScreen(
    articles: List<ArticleEntity>,
    importProgress: ImportProgressState?,
    selectedImportProfile: ReflowProfile,
    onSelectImportProfile: (ReflowProfile) -> Unit,
    errorMessage: String?,
    onDismissError: () -> Unit,
    onImportClick: () -> Unit,
    onCancelImport: () -> Unit,
    onLoadSampleClick: () -> Unit,
    onOpenArticle: (ArticleEntity) -> Unit,
    onUpdateStatus: (ArticleEntity, String) -> Unit,
    onReprocessArticle: (ArticleEntity, ReflowProfile) -> Unit,
    onDeleteArticle: (ArticleEntity) -> Unit,
    onDeleteArticles: (List<ArticleEntity>) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAbout: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var searchVisible by remember { mutableStateOf(false) }
    var activeFilter by remember { mutableStateOf(LibraryFilter.ALL) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var pendingDeleteBatch by remember { mutableStateOf<List<ArticleEntity>?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(errorMessage) {
        if (!errorMessage.isNullOrBlank()) {
            snackbarHostState.showSnackbar(errorMessage)
            onDismissError()
        }
    }

    LaunchedEffect(articles) {
        val validIds = articles.asSequence().map { it.id }.toSet()
        val pruned = selectedIds.intersect(validIds)
        if (pruned.size != selectedIds.size) selectedIds = pruned
        if (articles.isEmpty() && selectionMode) {
            selectionMode = false
            selectedIds = emptySet()
        }
    }

    BackHandler(enabled = selectionMode) {
        selectionMode = false
        selectedIds = emptySet()
    }

    val filtered = remember(articles, searchQuery, activeFilter) {
        val q = searchQuery.trim().lowercase()
        articles.filter { item ->
            val matchesStatus = when (activeFilter) {
                LibraryFilter.ALL -> true
                LibraryFilter.READING -> item.readingStatus == ArticleEntity.STATUS_READING
                LibraryFilter.UNREAD -> item.readingStatus == ArticleEntity.STATUS_UNREAD
                LibraryFilter.COMPLETED -> item.readingStatus == ArticleEntity.STATUS_COMPLETED
            }
            val matchesQuery = q.isEmpty() ||
                item.title.lowercase().contains(q) ||
                item.authors.lowercase().contains(q)
            matchesStatus && matchesQuery
        }
    }

    val allFilteredSelected = filtered.isNotEmpty() && filtered.all { it.id in selectedIds }

    fun toggleArticleSelection(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    fun requestDeleteSelected() {
        val targets = articles.filter { it.id in selectedIds }
        if (targets.isNotEmpty()) {
            pendingDeleteBatch = targets
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = if (selectionMode) 6.dp else 18.dp, end = 6.dp, top = 10.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selectionMode) {
                        IconButton(onClick = {
                            selectionMode = false
                            selectedIds = emptySet()
                        }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_close))
                        }
                        Text(
                            text = if (selectedIds.isEmpty()) {
                                stringResource(R.string.library_select_prompt)
                            } else {
                                pluralStringResource(R.plurals.library_selected_count, selectedIds.size, selectedIds.size)
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (filtered.isNotEmpty()) {
                            TextButton(onClick = {
                                val tabIds = filtered.map { it.id }.toSet()
                                selectedIds = if (allFilteredSelected) {
                                    selectedIds - tabIds
                                } else {
                                    selectedIds + tabIds
                                }
                            }) {
                                Text(
                                    text = stringResource(
                                        if (allFilteredSelected) R.string.library_deselect_all_tab
                                        else R.string.library_select_all_tab
                                    ),
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                        IconButton(
                            onClick = { requestDeleteSelected() },
                            enabled = selectedIds.isNotEmpty()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = stringResource(R.string.action_delete),
                                tint = if (selectedIds.isNotEmpty()) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                }
                            )
                        }
                    } else if (searchVisible) {
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onBackground
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                Box {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.library_search_hint),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    inner()
                                }
                            }
                        )
                        IconButton(onClick = {
                            searchQuery = ""
                            searchVisible = false
                        }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_close))
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.weight(1f)
                        )
                        if (articles.isNotEmpty()) {
                            IconButton(onClick = {
                                selectionMode = true
                                selectedIds = emptySet()
                            }) {
                                Icon(
                                    imageVector = Icons.Default.Checklist,
                                    contentDescription = stringResource(R.string.library_select_mode_action)
                                )
                            }
                        }
                        IconButton(onClick = { searchVisible = true }) {
                            Icon(Icons.Default.Search, contentDescription = stringResource(R.string.action_search))
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.action_settings))
                        }
                        IconButton(onClick = onOpenAbout) {
                            Icon(Icons.Default.Info, contentDescription = stringResource(R.string.action_about))
                        }
                    }
                }

                // Editorial minimalist text filter tabs (usable in normal and selection modes)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    FilterTab(
                        label = stringResource(R.string.library_filter_all),
                        selected = activeFilter == LibraryFilter.ALL,
                        onClick = { activeFilter = LibraryFilter.ALL }
                    )
                    FilterTab(
                        label = stringResource(R.string.library_filter_reading),
                        selected = activeFilter == LibraryFilter.READING,
                        onClick = { activeFilter = LibraryFilter.READING }
                    )
                    FilterTab(
                        label = stringResource(R.string.library_filter_unread),
                        selected = activeFilter == LibraryFilter.UNREAD,
                        onClick = { activeFilter = LibraryFilter.UNREAD }
                    )
                    FilterTab(
                        label = stringResource(R.string.library_filter_completed),
                        selected = activeFilter == LibraryFilter.COMPLETED,
                        onClick = { activeFilter = LibraryFilter.COMPLETED }
                    )
                }

                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
                )
            }
        },
        bottomBar = {
            if (selectionMode) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background)
                        .navigationBarsPadding()
                ) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                selectionMode = false
                                selectedIds = emptySet()
                            },
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.action_cancel),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                        Button(
                            onClick = { requestDeleteSelected() },
                            enabled = selectedIds.isNotEmpty(),
                            shape = RoundedCornerShape(4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (selectedIds.isEmpty()) {
                                    stringResource(R.string.library_delete_action)
                                } else {
                                    pluralStringResource(R.plurals.library_delete_selected_button, selectedIds.size, selectedIds.size)
                                },
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            } else if (articles.isNotEmpty() || importProgress != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background)
                        .navigationBarsPadding()
                ) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ImportProfileSelectorButton(
                            selected = selectedImportProfile,
                            enabled = true,
                            onSelect = onSelectImportProfile
                        )
                        Button(
                            onClick = onImportClick,
                            shape = RoundedCornerShape(4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(
                                    if (importProgress != null) R.string.library_import_queue_add_button
                                    else R.string.library_import_button
                                ),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (importProgress != null && articles.isNotEmpty()) {
                ImportQueueBanner(
                    importProgress = importProgress,
                    onCancelImport = onCancelImport
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (articles.isEmpty() && importProgress == null) {
                    EmptyLibraryView(
                        selectedImportProfile = selectedImportProfile,
                        onSelectImportProfile = onSelectImportProfile,
                        onImportClick = onImportClick,
                        onLoadSampleClick = onLoadSampleClick
                    )
                } else if (articles.isEmpty() && importProgress != null) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        ImportQueueBanner(
                            importProgress = importProgress,
                            onCancelImport = onCancelImport,
                            centeredEmptyLayout = true
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        items(filtered, key = { it.id }) { article ->
                            val isSelected = article.id in selectedIds
                            ArticleListRow(
                                article = article,
                                selectionMode = selectionMode,
                                isSelected = isSelected,
                                onClick = {
                                    if (selectionMode) {
                                        toggleArticleSelection(article.id)
                                    } else {
                                        onOpenArticle(article)
                                    }
                                },
                                onLongClick = {
                                    if (!selectionMode) {
                                        selectionMode = true
                                        selectedIds = setOf(article.id)
                                    } else {
                                        toggleArticleSelection(article.id)
                                    }
                                },
                                onEnterSelectionMode = {
                                    selectionMode = true
                                    selectedIds = setOf(article.id)
                                },
                                onMarkCompleted = { onUpdateStatus(article, ArticleEntity.STATUS_COMPLETED) },
                                onMarkReading = { onUpdateStatus(article, ArticleEntity.STATUS_READING) },
                                onMarkUnread = { onUpdateStatus(article, ArticleEntity.STATUS_UNREAD) },
                                onReprocessWithProfile = { profile -> onReprocessArticle(article, profile) },
                                onRequestDelete = { pendingDeleteBatch = listOf(article) }
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 18.dp),
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDeleteBatch?.let { targets ->
        val isSingle = targets.size == 1
        AlertDialog(
            onDismissRequest = { pendingDeleteBatch = null },
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Text(
                    text = if (isSingle) {
                        stringResource(R.string.library_delete_title)
                    } else {
                        pluralStringResource(R.plurals.library_delete_batch_title, targets.size, targets.size)
                    },
                    style = MaterialTheme.typography.titleMedium
                )
            },
            text = {
                Text(
                    text = if (isSingle) {
                        stringResource(R.string.library_delete_message, targets[0].title)
                    } else {
                        pluralStringResource(R.plurals.library_delete_batch_message, targets.size, targets.size)
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (isSingle) {
                        onDeleteArticle(targets[0])
                    } else {
                        onDeleteArticles(targets)
                    }
                    selectedIds = selectedIds - targets.map { it.id }.toSet()
                    if (selectionMode && selectedIds.isEmpty()) {
                        selectionMode = false
                    }
                    pendingDeleteBatch = null
                }) {
                    Text(stringResource(R.string.library_delete_action), color = MaterialTheme.colorScheme.secondary)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteBatch = null }) {
                    Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        )
    }
}

@Composable
private fun ImportQueueBanner(
    importProgress: ImportProgressState,
    onCancelImport: () -> Unit,
    centeredEmptyLayout: Boolean = false
) {
    val isQueue = importProgress.queueTotal > 1
    val frac = if (importProgress.total > 0) {
        (importProgress.current.toFloat() / importProgress.total).coerceIn(0f, 1f)
    } else {
        0f
    }
    val remainingInQueue = (importProgress.queueTotal - importProgress.queuePosition).coerceAtLeast(0)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (centeredEmptyLayout) Color.Transparent
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
            )
            .padding(
                horizontal = if (centeredEmptyLayout) 32.dp else 18.dp,
                vertical = if (centeredEmptyLayout) 16.dp else 10.dp
            )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isQueue) {
                        stringResource(
                            R.string.library_importing_queue_title,
                            importProgress.queuePosition,
                            importProgress.queueTotal
                        )
                    } else {
                        stringResource(R.string.library_importing_title)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                if (importProgress.currentFileName.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = importProgress.currentFileName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            TextButton(onClick = onCancelImport) {
                Text(
                    text = stringResource(
                        if (isQueue) R.string.library_cancel_queue else R.string.action_cancel
                    ),
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { frac },
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp),
            color = MaterialTheme.colorScheme.secondary,
            trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
        )
        Spacer(modifier = Modifier.height(6.dp))
        val progressText = stringResource(R.string.library_importing_progress, (frac * 100f).roundToInt())
        val statusLine = if (remainingInQueue > 0) {
            "$progressText  ·  ${pluralStringResource(R.plurals.library_importing_queue_remaining, remainingInQueue, remainingInQueue)}"
        } else {
            progressText
        }
        Text(
            text = statusLine,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun FilterTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .defaultMinSize(minHeight = 48.dp)
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(3.dp))
        Box(
            modifier = Modifier
                .width(if (selected) 24.dp else 0.dp)
                .height(1.5.dp)
                .background(MaterialTheme.colorScheme.secondary)
        )
    }
}

@Composable
private fun ImportProfileSelectorButton(
    selected: ReflowProfile,
    enabled: Boolean,
    onSelect: (ReflowProfile) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val shortLabel = when (selected) {
        ReflowProfile.AUTO -> stringResource(R.string.profile_auto_short)
        ReflowProfile.ARTICLE -> stringResource(R.string.profile_article_short)
        ReflowProfile.DISSERTATION -> stringResource(R.string.profile_dissertation_short)
    }
    Box {
        OutlinedButton(
            onClick = { expanded = true },
            enabled = enabled,
            shape = RoundedCornerShape(4.dp)
        ) {
            Text(
                text = stringResource(R.string.library_import_profile_label, shortLabel),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.profile_auto)) },
                onClick = {
                    expanded = false
                    onSelect(ReflowProfile.AUTO)
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.profile_article)) },
                onClick = {
                    expanded = false
                    onSelect(ReflowProfile.ARTICLE)
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.profile_dissertation)) },
                onClick = {
                    expanded = false
                    onSelect(ReflowProfile.DISSERTATION)
                }
            )
        }
    }
}

@Composable
private fun EmptyLibraryView(
    selectedImportProfile: ReflowProfile,
    onSelectImportProfile: (ReflowProfile) -> Unit,
    onImportClick: () -> Unit,
    onLoadSampleClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start
    ) {
        Text(
            text = stringResource(R.string.library_empty_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.library_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onImportClick,
                shape = RoundedCornerShape(4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Text(stringResource(R.string.library_import_button))
            }
            ImportProfileSelectorButton(
                selected = selectedImportProfile,
                enabled = true,
                onSelect = onSelectImportProfile
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedButton(
            onClick = onLoadSampleClick,
            shape = RoundedCornerShape(4.dp)
        ) {
            Text(
                text = stringResource(R.string.library_load_sample),
                color = MaterialTheme.colorScheme.onBackground
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ArticleListRow(
    article: ArticleEntity,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onEnterSelectionMode: () -> Unit,
    onMarkCompleted: () -> Unit,
    onMarkReading: () -> Unit,
    onMarkUnread: () -> Unit,
    onReprocessWithProfile: (ReflowProfile) -> Unit,
    onRequestDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    var thumbBitmap by remember(article.coverThumbPath) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(article.coverThumbPath) {
        thumbBitmap = withContext(Dispatchers.IO) {
            article.coverThumbPath?.takeIf { File(it).isFile }?.let { path ->
                runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
            }
        }
    }

    val rowBg = if (selectionMode && isSelected) {
        MaterialTheme.colorScheme.secondary.copy(alpha = 0.12f)
    } else {
        Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top
    ) {
        if (selectionMode) {
            Checkbox(
                checked = isSelected,
                onCheckedChange = { onClick() },
                colors = CheckboxDefaults.colors(
                    checkedColor = MaterialTheme.colorScheme.secondary,
                    uncheckedColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                modifier = Modifier.padding(end = 10.dp, top = 8.dp)
            )
        }

        Box(
            modifier = Modifier
                .width(50.dp)
                .height(70.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            val thumb = thumbBitmap
            if (thumb != null) {
                Image(
                    bitmap = thumb,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = article.sourceFormat.uppercase().take(4),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = article.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (article.authors.isNotBlank()) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = article.authors,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            val pct = (article.currentProgressRatio * 100f).roundToInt().coerceIn(0, 100)
            val isPdf = article.sourceFormat == "pdf"
            val profileTag = if (isPdf) {
                val badge = if (article.documentProfile.equals("dissertation", ignoreCase = true)) {
                    stringResource(R.string.library_profile_badge_dissertation)
                } else {
                    stringResource(R.string.library_profile_badge_article)
                }
                " · $badge"
            } else {
                ""
            }
            Text(
                text = "${pluralStringResource(R.plurals.library_pages_format, article.pageCount, article.pageCount)}  |  " +
                    "${stringResource(R.string.library_columns_format, article.detectedColumns)}$profileTag  |  " +
                    stringResource(R.string.library_progress_format, pct),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { article.currentProgressRatio.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.5.dp),
                color = MaterialTheme.colorScheme.secondary,
                trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
            )
        }

        if (!selectionMode) {
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = stringResource(R.string.action_more_options),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false }
                ) {
                    if (article.readingStatus != ArticleEntity.STATUS_COMPLETED) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_mark_completed)) },
                            onClick = {
                                menuOpen = false
                                onMarkCompleted()
                            }
                        )
                    }
                    if (article.readingStatus != ArticleEntity.STATUS_READING) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_mark_reading)) },
                            onClick = {
                                menuOpen = false
                                onMarkReading()
                            }
                        )
                    }
                    if (article.readingStatus != ArticleEntity.STATUS_UNREAD) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_mark_unread)) },
                            onClick = {
                                menuOpen = false
                                onMarkUnread()
                            }
                        )
                    }
                    if (article.sourceFormat == "pdf") {
                        val isDissertation = article.documentProfile.equals("dissertation", ignoreCase = true)
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (isDissertation) R.string.library_reprocess_as_article
                                        else R.string.library_reprocess_as_dissertation
                                    )
                                )
                            },
                            onClick = {
                                menuOpen = false
                                onReprocessWithProfile(
                                    if (isDissertation) ReflowProfile.ARTICLE else ReflowProfile.DISSERTATION
                                )
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.library_select_mode_action)) },
                        onClick = {
                            menuOpen = false
                            onEnterSelectionMode()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.library_delete_action)) },
                        onClick = {
                            menuOpen = false
                            onRequestDelete()
                        }
                    )
                }
            }
        }
    }
}
