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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import moe.antimony.hoshi.R
import moe.antimony.hoshi.features.reader.ReaderBottomPanel
import moe.antimony.hoshi.features.reader.ReaderSheetSliderRow
import moe.antimony.hoshi.features.reader.ReaderSheetSwitchRow
import moe.antimony.hoshi.features.reader.readerSheetStyle

/** Page display options for the comic reader: contrast and gamma. */
@Composable
internal fun ComicDisplaySheet(
    state: ComicReaderUiState,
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
        }
    }
}

private fun formatToneValue(value: Float): String = String.format(Locale.ROOT, "%.2f", value)
