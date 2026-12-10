package moe.antimony.hoshi.features.study

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import java.util.Locale
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import moe.antimony.hoshi.features.settings.StaticSettingsDetailScaffold
import moe.antimony.hoshi.ui.HoshiButton
import moe.antimony.hoshi.ui.HoshiOutlinedButton
import moe.antimony.hoshi.ui.hoshiOutlinedTextFieldColors
import moe.antimony.hoshi.ui.theme.hoshiSurfaces

/** Same link the N2 drill uses: a classic token with only the gist scope. */
private const val GIST_TOKEN_URL = "https://github.com/settings/tokens/new?scopes=gist&description=Shiori%20study%20sync"

/** Settings → Advanced → Study Sync. */
@Composable
internal fun StudySyncSettingsView(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: StudySyncViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    ReaderSheetTheme {
        StaticSettingsDetailScaffold(
            title = stringResource(R.string.study_sync_title),
            onClose = onClose,
            modifier = modifier,
        ) { padding ->
            var tokenDraft by remember { mutableStateOf("") }
            val settings = state.settings
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .imePadding()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item {
                    Text(
                        text = stringResource(R.string.study_sync_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = hoshiSurfaces.muted,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp),
                    )
                }
                if (!state.loaded) return@LazyColumn

                if (settings.connected) {
                    item {
                        GroupCard {
                            Column(
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.study_sync_connected_as, settings.login),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = if (settings.lastSyncAt > 0) {
                                        stringResource(
                                            R.string.study_sync_last_at,
                                            DateUtils.getRelativeTimeSpanString(settings.lastSyncAt).toString(),
                                        )
                                    } else {
                                        stringResource(R.string.study_sync_last_never)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = hoshiSurfaces.muted,
                                )
                                if (settings.lastSyncAt > 0) {
                                    Text(
                                        text = stringResource(R.string.study_sync_today_minutes, formatMinutes(settings.lastTodayMinutes)),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = hoshiSurfaces.muted,
                                    )
                                }
                                if (state.pendingCaptures > 0 || settings.capturesSent > 0) {
                                    Text(
                                        text = stringResource(R.string.study_sync_captures_status, settings.capturesSent, state.pendingCaptures),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = hoshiSurfaces.muted,
                                    )
                                }
                                if (settings.lastError.isNotBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    ReaderSheetErrorMessage(failureText(settings.lastErrorKind, settings.lastError))
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    HoshiButton(onClick = viewModel::syncNow, enabled = !state.busy) {
                                        if (state.busy) {
                                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Spacer(Modifier.width(8.dp))
                                            Text(stringResource(R.string.study_sync_syncing))
                                        } else {
                                            Text(stringResource(R.string.study_sync_now))
                                        }
                                    }
                                    HoshiOutlinedButton(onClick = viewModel::disconnect, enabled = !state.busy) {
                                        Text(stringResource(R.string.study_sync_disconnect))
                                    }
                                }
                            }
                            GroupDivider()
                            ReaderSheetSwitchRow(
                                label = stringResource(R.string.study_sync_daily),
                                supportingText = stringResource(R.string.study_sync_daily_description),
                                checked = settings.dailySync,
                                onCheckedChange = viewModel::setDaily,
                            )
                        }
                    }
                }

                if (!settings.connected || settings.lastErrorKind == StudySyncFailure.TokenRefused) {
                    item {
                        Column {
                            SectionTitle(stringResource(R.string.study_sync_token_label))
                            GroupCard {
                                Column(
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.study_sync_token_help),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = hoshiSurfaces.muted,
                                    )
                                    TextButton(
                                        onClick = {
                                            runCatching {
                                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GIST_TOKEN_URL)))
                                            }
                                        },
                                    ) {
                                        Text(stringResource(R.string.study_sync_open_token_page))
                                    }
                                    OutlinedTextField(
                                        value = tokenDraft,
                                        onValueChange = { tokenDraft = it },
                                        placeholder = { Text(stringResource(R.string.study_sync_token_placeholder)) },
                                        singleLine = true,
                                        visualTransformation = PasswordVisualTransformation(),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                        colors = hoshiOutlinedTextFieldColors(),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    state.connectError?.let { failure ->
                                        ReaderSheetErrorMessage(failureText(failure, ""))
                                    }
                                    HoshiButton(
                                        onClick = {
                                            val draft = tokenDraft
                                            tokenDraft = ""
                                            viewModel.connect(draft)
                                        },
                                        enabled = tokenDraft.isNotBlank() && !state.busy,
                                    ) {
                                        if (state.busy) {
                                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        Text(stringResource(R.string.study_sync_connect))
                                    }
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
}

@Composable
private fun failureText(failure: StudySyncFailure?, detail: String): String = when (failure) {
    StudySyncFailure.TokenRefused -> stringResource(R.string.study_sync_error_token)
    StudySyncFailure.GistNotFound -> stringResource(R.string.study_sync_error_gist)
    StudySyncFailure.Offline -> stringResource(R.string.study_sync_error_offline)
    StudySyncFailure.DamagedFile -> stringResource(R.string.study_sync_error_damaged)
    StudySyncFailure.NotConfigured, StudySyncFailure.Server, null ->
        stringResource(R.string.study_sync_error_other, detail.ifBlank { "?" })
}

private fun formatMinutes(minutes: Double): String =
    if (minutes >= 10 || minutes == 0.0) minutes.toInt().toString() else String.format(Locale.getDefault(), "%.1f", minutes)
