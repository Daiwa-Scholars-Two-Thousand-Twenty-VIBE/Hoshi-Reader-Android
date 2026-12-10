package moe.antimony.hoshi.features.translation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import moe.antimony.hoshi.R
import moe.antimony.hoshi.features.reader.ReaderBottomPanel
import moe.antimony.hoshi.features.reader.ReaderSheetCard
import moe.antimony.hoshi.features.reader.ReaderSheetErrorMessage
import moe.antimony.hoshi.features.reader.readerSheetStyle
import moe.antimony.hoshi.features.study.SendToCapturesButton
import moe.antimony.hoshi.ui.HoshiButton
import moe.antimony.hoshi.ui.HoshiOutlinedButton
import moe.antimony.hoshi.ui.theme.hoshiSurfaces

@Composable
internal fun SentenceTranslationSheet(
    uiState: SentenceTranslationUiState,
    settings: TranslationSettings,
    onRequestLlm: (forceRefresh: Boolean) -> Unit,
    onDownloadOfflineModel: () -> Unit,
    onToggleContext: () -> Unit,
    onRevealTranslation: () -> Unit,
    onDismiss: () -> Unit,
    /** Book title for "Send to Captures" (Study sync). */
    captureSource: String = "",
) {
    val request = uiState.request ?: return
    val context = LocalContext.current
    val hasContext = request.precedingContext.isNotEmpty() || request.followingContext.isNotEmpty()

    ReaderBottomPanel(
        sheetStyle = readerSheetStyle(),
        onDismiss = onDismiss,
        allowHalfHeight = true,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Translate,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.translation_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            SendToCapturesButton(
                sentence = request.sentence,
                translation = preferredTranslation(uiState),
                source = captureSource,
                word = request.selectedWord,
            )
            IconButton(onClick = { copyTextToClipboard(context, buildCopyPayload(request, uiState)) }) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = stringResource(R.string.translation_copy),
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.action_back),
                )
            }
        }
        HorizontalDivider(color = hoshiSurfaces.divider)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(vertical = 8.dp),
        ) {
            // Source sentence card
            ReaderSheetCard {
                Text(
                    text = stringResource(R.string.translation_source_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = hoshiSurfaces.muted,
                )
                Spacer(Modifier.height(6.dp))
                SelectionContainer {
                    Text(
                        text = highlightWordInSentence(request.sentence, request.selectedWord),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                if (hasContext) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onToggleContext)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.translation_context_toggle),
                            style = MaterialTheme.typography.labelMedium,
                            color = hoshiSurfaces.muted,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = if (uiState.showContext) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = hoshiSurfaces.muted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (uiState.showContext) {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 6.dp),
                            color = hoshiSurfaces.divider,
                        )
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                request.precedingContext.forEach { line ->
                                    Text(
                                        text = line,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = hoshiSurfaces.muted,
                                    )
                                }
                                Text(
                                    text = request.sentence,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                request.followingContext.forEach { line ->
                                    Text(
                                        text = line,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = hoshiSurfaces.muted,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (uiState.translationHidden) {
                TryFirstCard(onReveal = onRevealTranslation)
            } else {
                // AI / LLM section
                ReaderSheetCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.translation_ai_section_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        val llmSuccess = uiState.llmState as? TranslationSectionState.Success
                        if (llmSuccess != null && llmSuccess.value.streaming) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                            )
                        } else if (llmSuccess != null) {
                            if (llmSuccess.value.fromCache) {
                                Text(
                                    text = stringResource(R.string.translation_cached_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = hoshiSurfaces.muted,
                                )
                                Spacer(Modifier.width(4.dp))
                            }
                            IconButton(
                                onClick = { onRequestLlm(true) },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = stringResource(R.string.translation_refresh),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    when (val llm = uiState.llmState) {
                        TranslationSectionState.Idle -> {
                            HoshiOutlinedButton(
                                onClick = { onRequestLlm(false) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.translation_translate_with_ai))
                            }
                        }
                        TranslationSectionState.Loading -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                                Text(
                                    text = stringResource(R.string.translation_loading_ai),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = hoshiSurfaces.muted,
                                )
                            }
                        }
                        is TranslationSectionState.Success -> {
                            SelectionContainer {
                                Column {
                                    Text(
                                        text = llm.value.translation,
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    llm.value.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                                        HorizontalDivider(
                                            modifier = Modifier.padding(vertical = 10.dp),
                                            color = hoshiSurfaces.divider,
                                        )
                                        Text(
                                            text = stringResource(R.string.translation_grammar_notes_label),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = hoshiSurfaces.muted,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = notes,
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = llm.value.model,
                                style = MaterialTheme.typography.labelSmall,
                                color = hoshiSurfaces.muted,
                            )
                        }
                        TranslationSectionState.NotConfigured -> {
                            Text(
                                text = stringResource(R.string.translation_ai_not_configured_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = hoshiSurfaces.muted,
                            )
                        }
                        TranslationSectionState.NeedsModelDownload -> Unit
                        is TranslationSectionState.Error -> {
                            TranslationErrorMessage(llm)
                            Spacer(Modifier.height(6.dp))
                            TextButton(onClick = { onRequestLlm(true) }) {
                                Text(stringResource(R.string.settings_retry))
                            }
                        }
                    }
                }

                // Offline (ML Kit) section
                if (settings.offlineEnabled) {
                    ReaderSheetCard {
                        Text(
                            text = stringResource(R.string.translation_offline_section_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(8.dp))
                        when (val offline = uiState.offlineState) {
                            TranslationSectionState.Idle -> Unit
                            TranslationSectionState.Loading -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Text(
                                        text = stringResource(R.string.translation_loading_offline),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = hoshiSurfaces.muted,
                                    )
                                }
                            }
                            is TranslationSectionState.Success -> {
                                SelectionContainer {
                                    Text(
                                        text = offline.value,
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                }
                            }
                            TranslationSectionState.NeedsModelDownload -> {
                                Text(
                                    text = stringResource(R.string.translation_offline_model_missing_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = hoshiSurfaces.muted,
                                )
                                Spacer(Modifier.height(8.dp))
                                HoshiButton(
                                    onClick = onDownloadOfflineModel,
                                    enabled = !uiState.offlineModelDownloading,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    if (uiState.offlineModelDownloading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(stringResource(R.string.translation_offline_downloading))
                                    } else {
                                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(stringResource(R.string.translation_offline_download_action))
                                    }
                                }
                            }
                            TranslationSectionState.NotConfigured -> Unit
                            is TranslationSectionState.Error -> {
                                ReaderSheetErrorMessage(offline.message)
                                Spacer(Modifier.height(6.dp))
                                TextButton(onClick = onDownloadOfflineModel) {
                                    Text(stringResource(R.string.settings_retry))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Shows a plain-language explanation for known failures, with the technical detail under it. */
@Composable
internal fun TranslationErrorMessage(error: TranslationSectionState.Error) {
    val friendly = error.failure?.friendlyMessageRes()?.let { stringResource(it) }
    val text = if (friendly == null) error.message else friendly + "\n\n" + error.message
    ReaderSheetErrorMessage(text)
}

@StringRes
internal fun TranslationFailure.friendlyMessageRes(): Int? = when (this) {
    TranslationFailure.Authentication -> R.string.translation_error_auth
    TranslationFailure.RateLimited -> R.string.translation_error_rate_limited
    TranslationFailure.Billing -> R.string.translation_error_billing
    TranslationFailure.Overloaded -> R.string.translation_error_overloaded
    TranslationFailure.Offline -> R.string.translation_error_offline
    TranslationFailure.Timeout -> R.string.translation_error_timeout
    TranslationFailure.ModelUnavailable -> R.string.translation_error_not_found
    TranslationFailure.Refused -> R.string.translation_error_refused
    TranslationFailure.Configuration,
    TranslationFailure.Network,
    TranslationFailure.InvalidResponse,
    -> null
}

/** "Try first" mode: the reader reads the Japanese, then taps to check. Translations load meanwhile. */
@Composable
private fun TryFirstCard(onReveal: () -> Unit) {
    ReaderSheetCard {
        Text(
            text = stringResource(R.string.translation_try_first_prompt),
            style = MaterialTheme.typography.bodyMedium,
            color = hoshiSurfaces.muted,
        )
        Spacer(Modifier.height(10.dp))
        HoshiButton(
            onClick = onReveal,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.translation_show_translation))
        }
    }
}

internal fun highlightWordInSentence(sentence: String, word: String): AnnotatedString {
    if (word.isBlank()) return AnnotatedString(sentence)
    val index = sentence.indexOf(word)
    if (index < 0) return AnnotatedString(sentence)
    return buildAnnotatedString {
        append(sentence)
        addStyle(
            style = SpanStyle(
                fontWeight = FontWeight.Bold,
                textDecoration = TextDecoration.Underline,
            ),
            start = index,
            end = index + word.length,
        )
    }
}

private fun buildCopyPayload(request: TranslationRequest, uiState: SentenceTranslationUiState): String = buildString {
    append(request.sentence)
    if (uiState.translationHidden) return@buildString
    val llm = (uiState.llmState as? TranslationSectionState.Success)?.value
    val offline = (uiState.offlineState as? TranslationSectionState.Success)?.value
    val preferred = llm?.translation ?: offline
    if (!preferred.isNullOrBlank()) {
        append("\n\n")
        append(preferred)
    }
}

/** The AI translation when there is one, else the offline one. Still-streaming AI text is skipped. */
private fun preferredTranslation(uiState: SentenceTranslationUiState): String? {
    val llm = (uiState.llmState as? TranslationSectionState.Success)?.value?.takeUnless { it.streaming }
    val offline = (uiState.offlineState as? TranslationSectionState.Success)?.value
    return (llm?.translation ?: offline)?.takeIf { it.isNotBlank() }
}

private fun copyTextToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Sentence Translation", text))
}
