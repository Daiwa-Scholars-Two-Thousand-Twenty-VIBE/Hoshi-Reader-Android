package moe.antimony.hoshi.features.study

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.antimony.hoshi.R

/**
 * "Send to Captures": queues [sentence] (with [translation] and the book title) for the Legion's
 * study notes. Shown only once Study sync is connected. One call site each in the translation
 * sheet and the manga text panel.
 */
@Composable
internal fun SendToCapturesButton(
    sentence: String,
    translation: String?,
    source: String,
    word: String? = null,
    viewModel: StudyCaptureViewModel = hiltViewModel(),
) {
    val available by viewModel.available.collectAsStateWithLifecycle()
    if (!available || sentence.isBlank()) return
    val context = LocalContext.current
    // Marks the sentence as sent so a second tap does not queue it twice.
    var sentFor by remember { mutableStateOf<String?>(null) }
    val sent = sentFor == sentence
    val sentMessage = stringResource(R.string.captures_sent)
    val failedMessage = stringResource(R.string.captures_failed)
    IconButton(
        onClick = {
            if (sent) return@IconButton
            viewModel.send(sentence, translation, word, source) { ok ->
                if (ok) sentFor = sentence
                Toast.makeText(context, if (ok) sentMessage else failedMessage, Toast.LENGTH_SHORT).show()
            }
        },
    ) {
        Icon(
            imageVector = if (sent) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd,
            contentDescription = stringResource(R.string.captures_send),
        )
    }
}
