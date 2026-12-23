package io.github.gap19.demic.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.gap19.demic.R
import io.github.gap19.demic.core.dictionary.DictionaryLanguage
import io.github.gap19.demic.core.dictionary.DictionaryLookupResult
import io.github.gap19.demic.dictionary.AndroidDictionaryRepository
import kotlinx.coroutines.delay

/**
 * Non-modal Kindle-style dictionary peek card docked at the bottom of the reader when
 * a single word is selected. Leaves WebView's native selection handles active so the
 * reader can still drag handles to highlight a full sentence without interruption.
 */
@Composable
fun KindleDictionaryPeekCard(
    result: DictionaryLookupResult,
    selectedLanguage: DictionaryLanguage,
    surfaceColor: Color,
    fgColor: Color,
    mutedColor: Color,
    accentColor: Color,
    onSelectLanguage: (DictionaryLanguage) -> Unit,
    onExpand: () -> Unit,
    onHighlight: () -> Unit,
    onDismiss: () -> Unit,
    dockAtTop: Boolean = false,
    modifier: Modifier = Modifier
) {
    val activeEntry = result.entriesByLanguage[selectedLanguage]
    val insetModifier = if (dockAtTop) Modifier.statusBarsPadding() else Modifier.navigationBarsPadding()

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(insetModifier)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        shape = RoundedCornerShape(8.dp),
        color = surfaceColor,
        tonalElevation = 4.dp,
        shadowElevation = 6.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(0.75.dp, fgColor.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
                .padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeEntry?.headword ?: result.normalizedQuery.ifBlank { result.rawSelection },
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = fgColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (activeEntry != null && activeEntry.resolvedFromInflection &&
                        !activeEntry.headword.equals(result.normalizedQuery, ignoreCase = true)
                    ) {
                        Text(
                            text = stringResource(R.string.dictionary_inflected_from, activeEntry.headword),
                            style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                            color = mutedColor
                        )
                    }
                }

                DictionaryLanguagePills(
                    selected = selectedLanguage,
                    availableLanguages = result.entriesByLanguage.keys,
                    fgColor = fgColor,
                    mutedColor = mutedColor,
                    accentColor = accentColor,
                    onSelect = onSelectLanguage
                )

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = mutedColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            if (activeEntry != null) {
                if (selectedLanguage != DictionaryLanguage.PORTUGUESE && activeEntry.portugueseTranslations.isNotEmpty()) {
                    PortugueseTranslationCallout(
                        translations = activeEntry.portugueseTranslations,
                        fgColor = fgColor,
                        accentColor = accentColor,
                        compact = true
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }

                val previewSenses = activeEntry.senses.take(2)
                previewSenses.forEachIndexed { idx, sense ->
                    SenseLine(
                        number = idx + 1,
                        partOfSpeech = sense.partOfSpeech,
                        definition = sense.definition,
                        fgColor = fgColor,
                        accentColor = accentColor,
                        maxLines = 2
                    )
                    if (idx < previewSenses.lastIndex) Spacer(modifier = Modifier.height(3.dp))
                }
            } else {
                Text(
                    text = stringResource(R.string.dictionary_not_found, selectedLanguage.displayLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = mutedColor
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider(thickness = 0.5.dp, color = fgColor.copy(alpha = 0.12f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onHighlight) {
                    Text(
                        text = stringResource(R.string.action_highlight),
                        style = MaterialTheme.typography.labelMedium,
                        color = accentColor
                    )
                }
                TextButton(onClick = onExpand) {
                    Text(
                        text = stringResource(R.string.dictionary_expand),
                        style = MaterialTheme.typography.labelMedium,
                        color = fgColor
                    )
                }
            }
        }
    }
}

/**
 * Full interactive offline dictionary bottom sheet with live PT/EN/ES word lookup,
 * cross-lingual tabs, Portuguese translations for English and Spanish terms, and
 * passage study actions.
 */
@Composable
fun DictionaryModalSheetContent(
    initialQuery: String,
    documentLanguage: String,
    dictionaryRepository: AndroidDictionaryRepository,
    hasPassageActions: Boolean,
    canOpenOriginalPdf: Boolean,
    onHighlightPassage: () -> Unit,
    onCopyWord: (String) -> Unit,
    onOpenOriginalPdf: () -> Unit
) {
    var query by remember(initialQuery) { mutableStateOf(initialQuery) }
    var lookupResult by remember { mutableStateOf<DictionaryLookupResult?>(null) }
    var selectedLang by remember {
        mutableStateOf(DictionaryLanguage.fromDocumentLanguage(documentLanguage))
    }
    var manualLanguageOverride by remember { mutableStateOf<DictionaryLanguage?>(null) }

    LaunchedEffect(query, documentLanguage) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            lookupResult = null
            return@LaunchedEffect
        }
        if (lookupResult != null) {
            delay(120)
        }
        val res = dictionaryRepository.lookup(trimmed, documentLanguage)
        lookupResult = res
        val override = manualLanguageOverride
        selectedLang = when {
            override != null && (override in res.entriesByLanguage || !res.hasAnyResult) -> override
            else -> res.primaryLanguage
        }
    }

    val explicitLangEntry = lookupResult?.entriesByLanguage?.get(selectedLang)

    val fgColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val accentColor = MaterialTheme.colorScheme.secondary

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 300.dp, max = 540.dp)
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .navigationBarsPadding()
    ) {
        Text(
            text = stringResource(R.string.dictionary_sheet_title),
            style = MaterialTheme.typography.titleMedium,
            color = fgColor
        )
        Spacer(modifier = Modifier.height(10.dp))

        // Editable offline search field
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(5.dp))
                .background(fgColor.copy(alpha = 0.05f))
                .border(0.75.dp, fgColor.copy(alpha = 0.15f), RoundedCornerShape(5.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = mutedColor,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            BasicTextField(
                value = query,
                onValueChange = {
                    manualLanguageOverride = null
                    query = it
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = fgColor),
                cursorBrush = SolidColor(accentColor),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) {
                            Text(
                                text = stringResource(R.string.dictionary_search_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = mutedColor
                            )
                        }
                        inner()
                    }
                }
            )
            if (query.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.action_close),
                    tint = mutedColor,
                    modifier = Modifier
                        .size(18.dp)
                        .clickable { query = "" }
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        DictionaryLanguagePills(
            selected = selectedLang,
            availableLanguages = lookupResult?.entriesByLanguage?.keys.orEmpty(),
            fgColor = fgColor,
            mutedColor = mutedColor,
            accentColor = accentColor,
            onSelect = { lang ->
                manualLanguageOverride = lang
                selectedLang = lang
            }
        )

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(thickness = 0.5.dp, color = fgColor.copy(alpha = 0.14f))
        Spacer(modifier = Modifier.height(10.dp))

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
        ) {
            val entry = explicitLangEntry
            if (entry != null) {
                Text(
                    text = entry.headword,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = fgColor
                )
                if (entry.resolvedFromInflection && !entry.headword.equals(entry.matchedQuery, ignoreCase = true)) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.dictionary_inflected_from, entry.headword),
                        style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                        color = mutedColor
                    )
                }
                if (entry.alsoFormOfLemmas.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.dictionary_also_form_of,
                                entry.alsoFormOfLemmas.joinToString(", ")
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = accentColor,
                            modifier = Modifier.clickable {
                                manualLanguageOverride = selectedLang
                                query = entry.alsoFormOfLemmas.first()
                            }
                        )
                    }
                }

                if (selectedLang != DictionaryLanguage.PORTUGUESE && entry.portugueseTranslations.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    PortugueseTranslationCallout(
                        translations = entry.portugueseTranslations,
                        fgColor = fgColor,
                        accentColor = accentColor,
                        compact = false
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                entry.senses.forEachIndexed { idx, sense ->
                    SenseLine(
                        number = idx + 1,
                        partOfSpeech = sense.partOfSpeech,
                        definition = sense.definition,
                        fgColor = fgColor,
                        accentColor = accentColor,
                        maxLines = Int.MAX_VALUE
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
            } else if (query.trim().isNotEmpty()) {
                Text(
                    text = stringResource(R.string.dictionary_not_found, selectedLang.displayLabel),
                    style = MaterialTheme.typography.bodyMedium,
                    color = mutedColor,
                    modifier = Modifier.padding(vertical = 14.dp)
                )
            }
        }

        if (hasPassageActions || explicitLangEntry != null) {
            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(thickness = 0.5.dp, color = fgColor.copy(alpha = 0.14f))
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (hasPassageActions) {
                    Button(
                        onClick = onHighlightPassage,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Text(stringResource(R.string.action_highlight))
                    }
                }
                val copyTarget = explicitLangEntry?.headword ?: query.trim()
                if (copyTarget.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { onCopyWord(copyTarget) },
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(stringResource(R.string.action_copy), color = fgColor)
                    }
                }
                if (hasPassageActions && canOpenOriginalPdf) {
                    OutlinedButton(
                        onClick = onOpenOriginalPdf,
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(stringResource(R.string.reader_original_pdf), color = fgColor)
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun DictionaryLanguagePills(
    selected: DictionaryLanguage,
    availableLanguages: Set<DictionaryLanguage>,
    fgColor: Color,
    mutedColor: Color,
    accentColor: Color,
    onSelect: (DictionaryLanguage) -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DictionaryLanguage.entries.forEach { lang ->
            val isSelected = lang == selected
            val hasMatch = lang in availableLanguages
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (isSelected) accentColor.copy(alpha = 0.15f) else Color.Transparent)
                    .border(
                        width = 0.75.dp,
                        color = if (isSelected) accentColor else fgColor.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(4.dp)
                    )
                    .clickable { onSelect(lang) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = lang.code.uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                    ),
                    color = if (isSelected) fgColor else mutedColor
                )
                if (hasMatch) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(accentColor)
                    )
                }
            }
        }
    }
}

@Composable
private fun PortugueseTranslationCallout(
    translations: List<String>,
    fgColor: Color,
    accentColor: Color,
    compact: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(accentColor.copy(alpha = 0.10f))
            .padding(horizontal = 10.dp, vertical = if (compact) 5.dp else 8.dp)
    ) {
        Text(
            text = stringResource(R.string.dictionary_pt_translation_label),
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = accentColor
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = translations.joinToString(", "),
            style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = fgColor,
            maxLines = if (compact) 1 else 3,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SenseLine(
    number: Int,
    partOfSpeech: String,
    definition: String,
    fgColor: Color,
    accentColor: Color,
    maxLines: Int
) {
    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = fgColor.copy(alpha = 0.72f))) {
                append("$number. ")
            }
            if (partOfSpeech.isNotBlank()) {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic, fontWeight = FontWeight.Medium, color = accentColor)) {
                    append("$partOfSpeech ")
                }
            }
            withStyle(SpanStyle(color = fgColor)) {
                append(definition)
            }
        },
        style = MaterialTheme.typography.bodyMedium,
        maxLines = maxLines,
        overflow = if (maxLines < Int.MAX_VALUE) TextOverflow.Ellipsis else TextOverflow.Clip
    )
}
