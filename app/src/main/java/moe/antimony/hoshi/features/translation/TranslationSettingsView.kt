package moe.antimony.hoshi.features.translation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.antimony.hoshi.R
import moe.antimony.hoshi.features.reader.ReaderSheetErrorMessage
import moe.antimony.hoshi.features.reader.ReaderSheetSwitchRow
import moe.antimony.hoshi.features.reader.ReaderSheetTheme
import moe.antimony.hoshi.features.settings.GroupCard
import moe.antimony.hoshi.features.settings.GroupDivider
import moe.antimony.hoshi.features.settings.SectionTitle
import moe.antimony.hoshi.features.settings.SettingsDetailScaffold
import moe.antimony.hoshi.ui.HoshiButton
import moe.antimony.hoshi.ui.HoshiOutlinedButton
import moe.antimony.hoshi.ui.hoshiOutlinedTextFieldColors
import moe.antimony.hoshi.ui.theme.hoshiSurfaces

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranslationSettingsView(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TranslationViewModel = hiltViewModel(),
) {
    val loadState by viewModel.settingsLoadState.collectAsStateWithLifecycle()
    val offlineModelStatus by viewModel.offlineModelStatus.collectAsStateWithLifecycle()
    val offlineModelError by viewModel.offlineModelError.collectAsStateWithLifecycle()
    val cacheCount by viewModel.cacheCount.collectAsStateWithLifecycle()
    val connectionTest by viewModel.connectionTestState.collectAsStateWithLifecycle()
    val settingsError by viewModel.settingsError.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.refreshSettingsMetadata()
    }

    ReaderSheetTheme {
        SettingsDetailScaffold(
            state = loadState,
            title = stringResource(R.string.translation_title),
            onClose = onClose,
            onRetry = viewModel::retrySettingsLoad,
            modifier = modifier,
        ) { padding, settings ->
            var apiKeyDraft by remember { mutableStateOf("") }
            var modelDraft by remember(settings.llmModel) { mutableStateOf(settings.llmModel) }
            var endpointDraft by remember(settings.llmEndpointUrl) { mutableStateOf(settings.llmEndpointUrl) }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .imePadding()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item { Spacer(Modifier.height(4.dp)) }

                settingsError?.let { error ->
                    item { ReaderSheetErrorMessage(error) }
                }

                // General toggle
                item {
                    GroupCard {
                        ReaderSheetSwitchRow(
                            label = stringResource(R.string.translation_enabled),
                            supportingText = stringResource(R.string.translation_enabled_description),
                            checked = settings.enabled,
                            onCheckedChange = { enabled ->
                                viewModel.updateSettings { it.copy(enabled = enabled) }
                            },
                        )
                        GroupDivider()
                        ReaderSheetSwitchRow(
                            label = stringResource(R.string.translation_try_first),
                            supportingText = stringResource(R.string.translation_try_first_description),
                            checked = settings.tryFirst,
                            onCheckedChange = { tryFirst ->
                                viewModel.updateSettings { it.copy(tryFirst = tryFirst) }
                            },
                        )
                    }
                }

                // Offline ML Kit section
                item {
                    Column {
                        SectionTitle(stringResource(R.string.translation_offline_section_title))
                        GroupCard {
                            ReaderSheetSwitchRow(
                                label = stringResource(R.string.translation_offline_enabled),
                                supportingText = stringResource(R.string.translation_offline_enabled_description),
                                checked = settings.offlineEnabled,
                                onCheckedChange = { enabled ->
                                    viewModel.updateSettings { it.copy(offlineEnabled = enabled) }
                                },
                            )
                            GroupDivider()
                            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                                val statusText = when (offlineModelStatus) {
                                    OfflineModelStatus.Downloaded -> stringResource(R.string.translation_offline_status_downloaded)
                                    OfflineModelStatus.NotDownloaded -> stringResource(R.string.translation_offline_status_not_downloaded)
                                    OfflineModelStatus.Downloading -> stringResource(R.string.translation_offline_downloading)
                                    OfflineModelStatus.Error -> stringResource(R.string.translation_offline_status_error)
                                    OfflineModelStatus.Unknown -> stringResource(R.string.loading)
                                }
                                Text(
                                    text = stringResource(R.string.translation_offline_japanese_model),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = hoshiSurfaces.muted,
                                )
                                offlineModelError?.let { err ->
                                    Spacer(Modifier.height(6.dp))
                                    ReaderSheetErrorMessage(err)
                                }
                                Spacer(Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (offlineModelStatus != OfflineModelStatus.Downloaded) {
                                        HoshiButton(
                                            onClick = { viewModel.downloadOfflineModelForActiveRequest("ja") },
                                            enabled = offlineModelStatus != OfflineModelStatus.Downloading,
                                        ) {
                                            if (offlineModelStatus == OfflineModelStatus.Downloading) {
                                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                                Spacer(Modifier.width(8.dp))
                                            }
                                            Text(stringResource(R.string.translation_offline_download_action))
                                        }
                                    } else {
                                        HoshiOutlinedButton(
                                            onClick = { viewModel.deleteOfflineModel("ja") },
                                        ) {
                                            Text(stringResource(R.string.translation_offline_delete_action))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // AI / LLM section
                item {
                    Column {
                        SectionTitle(stringResource(R.string.translation_ai_section_title))
                        GroupCard {
                            ReaderSheetSwitchRow(
                                label = stringResource(R.string.translation_ai_enabled),
                                supportingText = stringResource(R.string.translation_ai_enabled_description),
                                checked = settings.llmEnabled,
                                onCheckedChange = { enabled ->
                                    viewModel.updateSettings { it.copy(llmEnabled = enabled) }
                                },
                            )
                            GroupDivider()
                            ReaderSheetSwitchRow(
                                label = stringResource(R.string.translation_ai_auto_run),
                                supportingText = stringResource(R.string.translation_ai_auto_run_description),
                                checked = settings.llmAutoRun,
                                enabled = settings.llmEnabled,
                                onCheckedChange = { autoRun ->
                                    viewModel.updateSettings { it.copy(llmAutoRun = autoRun) }
                                },
                            )
                            GroupDivider()
                            ReaderSheetSwitchRow(
                                label = stringResource(R.string.translation_ai_surrounding_context),
                                supportingText = stringResource(R.string.translation_ai_surrounding_context_description),
                                checked = settings.includeSurroundingContext,
                                onCheckedChange = { includeContext ->
                                    viewModel.updateSettings { it.copy(includeSurroundingContext = includeContext) }
                                },
                            )
                            GroupDivider()
                            ReaderSheetSwitchRow(
                                label = stringResource(R.string.translation_ai_grammar_notes),
                                supportingText = stringResource(R.string.translation_ai_grammar_notes_description),
                                checked = settings.includeGrammarNotes,
                                onCheckedChange = { includeNotes ->
                                    viewModel.updateSettings { it.copy(includeGrammarNotes = includeNotes) }
                                },
                            )
                            GroupDivider()
                            ReaderSheetSwitchRow(
                                label = stringResource(R.string.translation_ai_simple_japanese),
                                supportingText = stringResource(R.string.translation_ai_simple_japanese_description),
                                checked = settings.explainInSimpleJapanese,
                                enabled = settings.includeGrammarNotes,
                                onCheckedChange = { simple ->
                                    viewModel.updateSettings { it.copy(explainInSimpleJapanese = simple) }
                                },
                            )
                            GroupDivider()
                            Column(
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                // Provider picker
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(R.string.translation_provider_label),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        listOf(
                                            LlmProvider.Anthropic to R.string.translation_provider_claude,
                                            LlmProvider.OpenRouter to R.string.translation_provider_openrouter,
                                            LlmProvider.Custom to R.string.translation_provider_custom,
                                        ).forEach { (provider, labelRes) ->
                                            FilterChip(
                                                selected = settings.llmProvider == provider,
                                                onClick = {
                                                    apiKeyDraft = ""
                                                    viewModel.switchProvider(provider)
                                                },
                                                label = { Text(stringResource(labelRes)) },
                                            )
                                        }
                                    }
                                }

                                // API Key
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(R.string.translation_api_key_label),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = stringResource(
                                            if (settings.hasApiKey) {
                                                R.string.translation_api_key_saved
                                            } else {
                                                R.string.translation_api_key_missing
                                            },
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = hoshiSurfaces.muted,
                                    )
                                    val keyPlaceholder = when (settings.llmProvider) {
                                        LlmProvider.Anthropic -> R.string.translation_api_key_placeholder_claude
                                        LlmProvider.OpenRouter, LlmProvider.Custom -> R.string.translation_api_key_placeholder
                                    }
                                    OutlinedTextField(
                                        value = apiKeyDraft,
                                        onValueChange = { apiKeyDraft = it },
                                        placeholder = { Text(stringResource(keyPlaceholder)) },
                                        singleLine = true,
                                        visualTransformation = PasswordVisualTransformation(),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                        colors = hoshiOutlinedTextFieldColors(),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        HoshiButton(
                                            onClick = {
                                                val draft = apiKeyDraft
                                                apiKeyDraft = ""
                                                viewModel.saveApiKey(draft, remove = false, provider = settings.llmProvider)
                                            },
                                            enabled = apiKeyDraft.isNotBlank(),
                                        ) {
                                            Text(stringResource(R.string.translation_save_key))
                                        }
                                        if (settings.hasApiKey) {
                                            HoshiOutlinedButton(
                                                onClick = {
                                                    apiKeyDraft = ""
                                                    viewModel.saveApiKey("", remove = true, provider = settings.llmProvider)
                                                },
                                            ) {
                                                Text(stringResource(R.string.translation_clear_key))
                                            }
                                        }
                                    }
                                }

                                // Model picker + text field
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(R.string.translation_model_label),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        TranslationSettings.recommendedModelsFor(settings.llmProvider).forEach { (id, label) ->
                                            FilterChip(
                                                selected = settings.llmModel == id,
                                                onClick = {
                                                    modelDraft = id
                                                    viewModel.updateSettings { it.copy(llmModel = id) }
                                                },
                                                label = { Text(label) },
                                            )
                                        }
                                    }
                                    OutlinedTextField(
                                        value = modelDraft,
                                        onValueChange = { modelDraft = it },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                        colors = hoshiOutlinedTextFieldColors(),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    if (modelDraft.trim() != settings.llmModel) {
                                        HoshiOutlinedButton(
                                            onClick = {
                                                val trimmed = modelDraft.trim()
                                                if (trimmed.isNotBlank()) {
                                                    viewModel.updateSettings { it.copy(llmModel = trimmed) }
                                                }
                                            },
                                        ) {
                                            Text(stringResource(R.string.translation_apply_model))
                                        }
                                    }
                                }

                                // Endpoint URL (editable for Custom provider)
                                if (settings.llmProvider == LlmProvider.Custom) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = stringResource(R.string.translation_endpoint_label),
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        OutlinedTextField(
                                            value = endpointDraft,
                                            onValueChange = { endpointDraft = it },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                            colors = hoshiOutlinedTextFieldColors(),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (endpointDraft.trim() != settings.llmEndpointUrl) {
                                                HoshiOutlinedButton(
                                                    onClick = { viewModel.saveEndpointUrl(endpointDraft) },
                                                ) {
                                                    Text(stringResource(R.string.translation_apply_endpoint))
                                                }
                                            }
                                            if (settings.llmEndpointUrl != DEFAULT_OPENROUTER_ENDPOINT) {
                                                TextButton(
                                                    onClick = {
                                                        endpointDraft = DEFAULT_OPENROUTER_ENDPOINT
                                                        viewModel.saveEndpointUrl(DEFAULT_OPENROUTER_ENDPOINT)
                                                    },
                                                ) {
                                                    Text(stringResource(R.string.translation_reset_default))
                                                }
                                            }
                                        }
                                    }
                                }

                                // Test connection
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    HoshiOutlinedButton(
                                        onClick = { viewModel.testLlmConnection(modelDraft, endpointDraft) },
                                        enabled = settings.hasApiKey && connectionTest != TranslationSectionState.Loading,
                                    ) {
                                        if (connectionTest == TranslationSectionState.Loading) {
                                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        Text(stringResource(R.string.translation_test_connection))
                                    }
                                }
                                when (val test = connectionTest) {
                                    is TranslationSectionState.Success -> {
                                        Text(
                                            text = stringResource(R.string.translation_test_success, test.value),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    is TranslationSectionState.Error -> {
                                        ReaderSheetErrorMessage(test.message)
                                    }
                                    else -> Unit
                                }
                            }
                        }
                    }
                }

                // Cache section
                item {
                    Column {
                        SectionTitle(stringResource(R.string.translation_cache_section_title))
                        GroupCard {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.translation_cache_entries, cacheCount),
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    Text(
                                        text = stringResource(R.string.translation_cache_description),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = hoshiSurfaces.muted,
                                    )
                                }
                                HoshiOutlinedButton(
                                    onClick = viewModel::clearCache,
                                    enabled = cacheCount > 0,
                                ) {
                                    Text(stringResource(R.string.translation_cache_clear))
                                }
                            }
                        }
                    }
                }

                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}
