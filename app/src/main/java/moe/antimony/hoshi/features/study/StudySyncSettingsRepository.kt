package moe.antimony.hoshi.features.study

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import moe.antimony.hoshi.di.IoDispatcher
import moe.antimony.hoshi.shiori.KeystoreTextCipher

private val Context.studySyncStore by preferencesDataStore("shiori_study_sync")

/** Everything Study sync remembers. The token is stored encrypted ([encryptedToken]) and never shown again. */
@Serializable
internal data class StudySyncSettings(
    val encryptedToken: String = "",
    /** GitHub login the token belongs to, shown as "Connected as …". */
    val login: String = "",
    /** The drill's gist, once found. Cleared when GitHub says it is gone. */
    val gistId: String = "",
    /** Daily background sync. Off until the reader turns it on. */
    val dailySync: Boolean = false,
    val lastSyncAt: Long = 0,
    /** Plain-language problem from the last sync, or blank. */
    val lastError: String = "",
    val lastErrorKind: StudySyncFailure? = null,
    /** Minutes uploaded for today by the last sync (shown on the settings screen). */
    val lastTodayMinutes: Double = 0.0,
    val capturesSent: Int = 0,
) {
    val connected: Boolean get() = encryptedToken.isNotBlank()
}

/** Settings plus the local queue of captures that have not reached the gist yet. */
@Singleton
internal class StudySyncSettingsRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val cipher: KeystoreTextCipher?,
    private val deviceIdFile: File,
    private val io: CoroutineDispatcher,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher io: CoroutineDispatcher,
    ) : this(
        context.studySyncStore,
        KeystoreTextCipher(alias = "shiori.study.gist", aad = "study.gist.token"),
        // noBackupFilesDir: a phone restored from this one's Android backup must get its own id,
        // or two devices would write over each other's rows in the reading log.
        File(context.noBackupFilesDir, "shiori-study-device-id"),
        io,
    )

    private val settingsKey = stringPreferencesKey("settings")
    private val pendingKey = stringPreferencesKey("pending_captures")
    private val deviceIdLock = Mutex()

    val settings: Flow<StudySyncSettings> = store.data.map { decode(it[settingsKey]) }.distinctUntilChanged()
    val pendingCaptures: Flow<List<ShioriCapture>> = store.data.map { decodePending(it[pendingKey]) }.distinctUntilChanged()

    suspend fun current(): StudySyncSettings = settings.first()

    suspend fun update(transform: (StudySyncSettings) -> StudySyncSettings): StudySyncSettings {
        var next = StudySyncSettings()
        store.edit { prefs ->
            next = transform(decode(prefs[settingsKey]))
            prefs[settingsKey] = StudyGistFiles.json.encodeToString(StudySyncSettings.serializer(), next)
        }
        return next
    }

    /** Saves a checked token (encrypted) and forgets any earlier gist. */
    suspend fun saveToken(token: String, login: String) {
        val cipher = cipher ?: throw StudySyncException(StudySyncFailure.NotConfigured, "Secure storage unavailable")
        val encrypted = withContext(io) { cipher.encrypt(token) }
        update { it.copy(encryptedToken = encrypted, login = login, gistId = "", lastError = "", lastErrorKind = null) }
    }

    suspend fun disconnect() {
        update { StudySyncSettings() }
    }

    /** The token, or null when none is saved. Throws [StudySyncException] when it cannot be decrypted. */
    suspend fun token(): String? {
        val encrypted = current().encryptedToken.takeIf { it.isNotBlank() } ?: return null
        val cipher = cipher ?: throw StudySyncException(StudySyncFailure.NotConfigured, "Secure storage unavailable")
        return try {
            withContext(io) { cipher.decrypt(encrypted) }
        } catch (error: Exception) {
            throw StudySyncException(StudySyncFailure.TokenRefused, "The saved token could not be read. Paste it again.", error)
        }
    }

    suspend fun deviceId(): String = deviceIdLock.withLock {
        withContext(io) {
            deviceIdFile.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString().also { id ->
                    deviceIdFile.parentFile?.mkdirs()
                    deviceIdFile.writeText(id)
                }
        }
    }

    fun deviceName(): String =
        listOf(Build.MANUFACTURER, Build.MODEL).filter { !it.isNullOrBlank() }.distinct().joinToString(" ").ifBlank { "Android" }

    suspend fun enqueueCapture(capture: ShioriCapture) {
        store.edit { prefs ->
            val pending = decodePending(prefs[pendingKey])
            if (pending.none { it.id == capture.id }) prefs[pendingKey] = encodePending(pending + capture)
        }
    }

    /** Drops queued captures that are now safely in the gist. */
    suspend fun removePending(ids: Set<String>) {
        if (ids.isEmpty()) return
        store.edit { prefs ->
            prefs[pendingKey] = encodePending(decodePending(prefs[pendingKey]).filterNot { it.id in ids })
        }
    }

    private fun decode(raw: String?): StudySyncSettings =
        raw?.let { runCatching { StudyGistFiles.json.decodeFromString(StudySyncSettings.serializer(), it) }.getOrNull() }
            ?: StudySyncSettings()

    private val pendingSerializer = ListSerializer(ShioriCapture.serializer())

    private fun decodePending(raw: String?): List<ShioriCapture> =
        raw?.let { runCatching { StudyGistFiles.json.decodeFromString(pendingSerializer, it) }.getOrNull() }.orEmpty()

    private fun encodePending(list: List<ShioriCapture>): String =
        StudyGistFiles.json.encodeToString(pendingSerializer, list)
}
