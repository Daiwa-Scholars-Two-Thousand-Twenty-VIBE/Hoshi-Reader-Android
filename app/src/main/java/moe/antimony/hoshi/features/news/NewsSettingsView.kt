package moe.antimony.hoshi.features.news

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import moe.antimony.hoshi.R
import moe.antimony.hoshi.features.reader.ReaderSheetErrorMessage
import moe.antimony.hoshi.features.reader.ReaderSheetSwitchRow
import moe.antimony.hoshi.features.reader.ReaderSheetTheme
import moe.antimony.hoshi.features.settings.GroupCard
import moe.antimony.hoshi.features.settings.GroupDivider
import moe.antimony.hoshi.features.settings.StaticSettingsDetailScaffold
import moe.antimony.hoshi.ui.HoshiButton
import moe.antimony.hoshi.ui.theme.hoshiSurfaces

/** Settings → Advanced → NHK News. */
@Composable
internal fun NewsSettingsView(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: NewsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    ReaderSheetTheme {
        StaticSettingsDetailScaffold(
            title = stringResource(R.string.news_title),
            onClose = onClose,
            modifier = modifier,
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item {
                    Text(
                        text = stringResource(R.string.news_intro, NEWS_SHELF),
                        style = MaterialTheme.typography.bodyMedium,
                        color = hoshiSurfaces.muted,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp),
                    )
                }
                if (!state.loaded) return@LazyColumn
                val settings = state.settings
                item {
                    GroupCard {
                        ReaderSheetSwitchRow(
                            label = stringResource(R.string.news_enabled),
                            supportingText = stringResource(R.string.news_enabled_description),
                            checked = settings.enabled,
                            onCheckedChange = viewModel::setEnabled,
                        )
                        GroupDivider()
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val latest = state.latestIssue
                            Text(
                                text = if (latest != null) {
                                    pluralStringResource(R.plurals.news_status_latest, latest.itemCount, issueTitle(latest), latest.itemCount)
                                } else {
                                    stringResource(R.string.news_status_none)
                                },
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                            )
                            if (settings.lastSuccessAt > 0) {
                                Text(
                                    text = stringResource(
                                        R.string.news_status_fetched_at,
                                        DateUtils.getRelativeTimeSpanString(settings.lastSuccessAt).toString(),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = hoshiSurfaces.muted,
                                )
                            }
                            manualResultText(state.manualResult)?.let { message ->
                                Text(text = message, style = MaterialTheme.typography.bodySmall)
                            }
                            val failure = settings.lastFailure
                            if (failure != null && state.manualResult !is NewsRefreshResult.Fetched) {
                                Spacer(Modifier.height(4.dp))
                                ReaderSheetErrorMessage(failureText(failure, settings.lastError))
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                HoshiButton(
                                    onClick = viewModel::getTodaysNews,
                                    enabled = settings.enabled && !state.running,
                                ) {
                                    if (state.running) {
                                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(8.dp))
                                        Text(stringResource(R.string.news_fetching))
                                    } else {
                                        Text(stringResource(R.string.news_get_today))
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    Text(
                        text = stringResource(R.string.news_background_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = hoshiSurfaces.muted,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
}

private fun issueTitle(record: NewsIssueRecord): String =
    runCatching { NewsIssuePlanner.title(LocalDate.parse(record.date)) }.getOrDefault(record.date)

@Composable
private fun manualResultText(result: NewsRefreshResult?): String? = when (result) {
    is NewsRefreshResult.Fetched -> pluralStringResource(R.plurals.news_result_added, result.record.itemCount, result.record.itemCount)
    is NewsRefreshResult.Skipped -> when (result.reason) {
        NewsSkipReason.AlreadyHaveToday -> stringResource(R.string.news_result_already, NEWS_SHELF)
        else -> null
    }
    is NewsRefreshResult.Failed, null -> null
}

@Composable
private fun failureText(failure: NewsFailure, detail: String): String = when (failure) {
    NewsFailure.Offline -> stringResource(R.string.news_error_offline)
    NewsFailure.Feed -> stringResource(R.string.news_error_feed, detail.ifBlank { "?" })
    NewsFailure.NoStories -> stringResource(R.string.news_error_no_stories)
    NewsFailure.TitleTaken -> stringResource(R.string.news_error_title_taken)
    NewsFailure.Library -> stringResource(R.string.news_error_library, detail.ifBlank { "?" })
}
