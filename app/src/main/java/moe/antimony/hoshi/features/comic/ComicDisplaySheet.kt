package moe.antimony.hoshi.features.comic

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt
import moe.antimony.hoshi.R
import moe.antimony.hoshi.features.reader.ReaderBottomPanel
import moe.antimony.hoshi.features.reader.ReaderSheetSliderRow
import moe.antimony.hoshi.features.reader.ReaderSheetSwitchRow
import moe.antimony.hoshi.features.reader.readerSheetStyle

/** Page display options for the comic reader: tone, layout and Boox refresh control. */
@Composable
internal fun ComicDisplaySheet(
    state: ComicReaderUiState,
    settings: ComicReaderSettings,
    showEinkRefresh: Boolean,
    onSettingsChange: ((ComicReaderSettings) -> ComicReaderSettings) -> Unit,
    onPreviewTone: (ComicPageTone) -> Unit,
    onCommitTone: (ComicPageTone) -> Unit,
    onToneForBookOnly: (Boolean) -> Unit,
    onResetTone: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tone = state.pageTone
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
            Text(
                text = stringResource(R.string.comic_display_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onResetTone) {
                Text(stringResource(R.string.comic_tone_reset))
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 12.dp),
        ) {
            ReaderSheetSliderRow(
                label = stringResource(R.string.comic_tone_contrast),
                valueText = formatToneValue(tone.contrast),
                value = tone.contrast,
                range = ComicPageTone.CONTRAST_MIN..ComicPageTone.CONTRAST_MAX,
                steps = 19,
                onValueChange = { onPreviewTone(tone.copy(contrast = it)) },
                onValueChangeFinished = { onCommitTone(state.pageTone) },
                showTicks = false,
            )
            ReaderSheetSliderRow(
                label = stringResource(R.string.comic_tone_gamma),
                valueText = formatToneValue(tone.gamma),
                value = tone.gamma,
                range = ComicPageTone.GAMMA_MIN..ComicPageTone.GAMMA_MAX,
                steps = 20,
                onValueChange = { onPreviewTone(tone.copy(gamma = it)) },
                onValueChangeFinished = { onCommitTone(state.pageTone) },
                showTicks = false,
            )
            Text(
                text = stringResource(R.string.comic_tone_gamma_hint),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            ReaderSheetSwitchRow(
                label = stringResource(R.string.comic_tone_book_only),
                checked = state.toneForBookOnly,
                onCheckedChange = onToneForBookOnly,
                supportingText = stringResource(R.string.comic_tone_book_only_hint),
            )
            ComicSheetSectionTitle(stringResource(R.string.comic_layout_section))
            ReaderSheetSwitchRow(
                label = stringResource(R.string.comic_layout_spreads),
                checked = settings.twoPageSpreads,
                onCheckedChange = { on -> onSettingsChange { it.copy(twoPageSpreads = on) } },
                supportingText = stringResource(R.string.comic_layout_spreads_hint),
            )
            ReaderSheetSwitchRow(
                label = stringResource(R.string.comic_layout_auto_crop),
                checked = settings.autoCropMargins,
                onCheckedChange = { on -> onSettingsChange { it.copy(autoCropMargins = on) } },
                supportingText = stringResource(R.string.comic_layout_auto_crop_hint),
            )
            ReaderSheetSwitchRow(
                label = stringResource(R.string.comic_layout_tap_zones),
                checked = settings.tapZonesTurnPages,
                onCheckedChange = { on -> onSettingsChange { it.copy(tapZonesTurnPages = on) } },
                supportingText = stringResource(R.string.comic_layout_tap_zones_hint),
            )
            if (showEinkRefresh) {
                ComicSheetSectionTitle(stringResource(R.string.comic_eink_section))
                ReaderSheetSwitchRow(
                    label = stringResource(R.string.comic_eink_refresh_control),
                    checked = settings.einkRefreshControl,
                    onCheckedChange = { on -> onSettingsChange { it.copy(einkRefreshControl = on) } },
                    supportingText = stringResource(R.string.comic_eink_refresh_control_hint),
                )
                if (settings.einkRefreshControl) {
                    var every by remember(settings.einkFullRefreshEvery) {
                        mutableFloatStateOf(settings.einkFullRefreshEvery.toFloat())
                    }
                    val everyValue = every.roundToInt()
                    ReaderSheetSliderRow(
                        label = stringResource(R.string.comic_eink_full_refresh_every),
                        valueText = if (everyValue == 0) {
                            stringResource(R.string.comic_eink_full_refresh_never)
                        } else {
                            everyValue.toString()
                        },
                        value = every,
                        range = 0f..ComicReaderSettings.MAX_FULL_REFRESH_EVERY.toFloat(),
                        steps = ComicReaderSettings.MAX_FULL_REFRESH_EVERY - 1,
                        onValueChange = { every = it },
                        onValueChangeFinished = {
                            val pages = every.roundToInt()
                            onSettingsChange { it.copy(einkFullRefreshEvery = pages) }
                        },
                        showTicks = false,
                    )
                    ReaderSheetSwitchRow(
                        label = stringResource(R.string.comic_eink_fast_page_turns),
                        checked = settings.einkFastPageTurns,
                        onCheckedChange = { on -> onSettingsChange { it.copy(einkFastPageTurns = on) } },
                        supportingText = stringResource(R.string.comic_eink_fast_page_turns_hint),
                    )
                }
            }
        }
    }
}

@Composable
private fun ComicSheetSectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp),
    )
}

private fun formatToneValue(value: Float): String = String.format(Locale.ROOT, "%.2f", value)
