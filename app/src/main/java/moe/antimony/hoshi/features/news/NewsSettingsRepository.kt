package moe.antimony.hoshi.features.news

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val Context.newsStore by preferencesDataStore("shiori_news")

/**
 * A daily issue this feature imported. Retention deletes only books listed here, and only when the
 * library book in [folder] still has this [bookId].
 */
@Serializable
internal data class NewsIssueRecord(
    /** Issue day, ISO `yyyy-MM-dd`. */
    val date: String,
    val bookId: String,
    val folder: String,
    val epub: String,
    val itemCount: Int = 0,
    val createdAt: Long = 0,
)

internal enum class NewsFailure { Offline, Feed, NoStories, TitleTaken, Library }

@Serializable
internal data class NewsSettings(
    /** On by default in Shiori. */
    val enabled: Boolean = true,
    val issues: List<NewsIssueRecord> = emptyList(),
    val lastSuccessAt: Long = 0,
    /** Last failed automatic fetch, for the app-open retry pause. */
    val lastFailedAutoAttemptAt: Long = 0,
    val lastFailure: NewsFailure? = null,
    /** Original failure text from the last fetch, or blank. */
    val lastError: String = "",
)

@Singleton
internal class NewsSettingsRepository internal constructor(
    private val store: DataStore<Preferences>,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.newsStore)

    private val key = stringPreferencesKey("settings")

    val settings: Flow<NewsSettings> = store.data.map { decode(it[key]) }.distinctUntilChanged()

    suspend fun current(): NewsSettings = settings.first()

    suspend fun update(transform: (NewsSettings) -> NewsSettings): NewsSettings {
        var next = NewsSettings()
        store.edit { prefs ->
            next = transform(decode(prefs[key]))
            prefs[key] = json.encodeToString(NewsSettings.serializer(), next)
        }
        return next
    }

    private fun decode(raw: String?): NewsSettings =
        raw?.let { runCatching { json.decodeFromString(NewsSettings.serializer(), it) }.getOrNull() } ?: NewsSettings()

    private companion object {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
