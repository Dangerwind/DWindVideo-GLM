package dev.dwind.motion

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import android.provider.OpenableColumns
import android.util.Log
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val recoveryNotice = booleanPreferencesKey("recovered")
private val lastFolderKey = stringPreferencesKey("last_folder")

// App-level preferences (browser state) live separately from per-video session records
// so the history decoder never sees foreign keys.
private val Context.appPrefs by preferencesDataStore("motion_app")

// One Preferences DataStore holds one JSON record per video URI. Corruption is handled
// by starting from an empty store plus a user-visible adjustment notice.
private val Context.sessions by preferencesDataStore(
    "motion_sessions",
    corruptionHandler = ReplaceFileCorruptionHandler { error ->
        Log.w("DWindMotion", "Recovering damaged preferences", error)
        preferencesOf(recoveryNotice to true)
    }
)

/** One recently opened video with its persisted study state. */
data class Entry(
    val uri: String,
    val name: String,
    val opened: Long,
    val duration: Long = 0,
    val visible: Boolean = true,
    val study: Study = Study(),
    val repaired: Boolean = false
)

/**
 * JSON codec for [Entry]. Uses org.json (part of the platform) rather than adding a
 * serialization library; unknown or damaged fields fall back to defaults.
 */
internal object EntryCodec {
    fun encode(entry: Entry): String = JSONObject().apply {
        put("version", 1)
        put("name", entry.name)
        put("opened", entry.opened)
        put("duration", entry.duration)
        put("visible", entry.visible)
        val s = entry.study
        put("points", JSONArray().apply { Mark.entries.forEach { put(s.points[it] ?: JSONObject.NULL) } })
        put("position", s.position)
        put("speed", s.speed.toDouble())
        put("enter", s.enter)
        put("exit", s.exit)
        put("repeat", s.repeat)
        put("muted", s.muted)
        put("muteSlow", s.muteSlow)
        put("zoom", s.view.zoom.toDouble())
        put("x", s.view.x.toDouble())
        put("y", s.view.y.toDouble())
    }.toString()

    fun decode(uri: String, raw: String): Entry {
        val fallback = uri.toUri().lastPathSegment.orEmpty().substringAfterLast('/')
        return try {
            val obj = JSONObject(raw)
            require(obj.optInt("version", 1) == 1)
            val values = obj.optJSONArray("points")
            var points = Points()
            Mark.entries.forEach { mark ->
                if (values != null && !values.isNull(mark.ordinal)) points = points.with(mark, values.getLong(mark.ordinal))
            }
            fun number(key: String, default: Double) = obj.optDouble(key, default).toFloat()
            val study = Study(
                points, number("speed", SpeedProfile.DEFAULT_SPEED.toDouble()), obj.optInt("enter", 10), obj.optInt("exit", 10),
                obj.optBoolean("repeat"), obj.optBoolean("muted"), obj.optBoolean("muteSlow"),
                Viewport(number("zoom", 1.0), number("x", .5), number("y", .5)), obj.optLong("position")
            )
            val duration = obj.optLong("duration").coerceAtLeast(0)
            // Points recorded against an older, longer cut of the file are pruned here.
            val safe = study.restored(if (duration > 0) duration else Long.MAX_VALUE)
            Entry(uri, obj.optString("name", fallback), obj.optLong("opened"), duration,
                obj.optBoolean("visible", true), safe, repaired = safe != study)
        } catch (e: Exception) {
            Log.w("DWindMotion", "Invalid saved session", e)
            Entry(uri, fallback, 0, repaired = true)
        }
    }
}

/** Persistent per-video settings and recent list. Never touches the video files themselves. */
class Library(private val context: Context) {
    private fun key(uri: String) = stringPreferencesKey(uri)

    /** Folder the in-app browser last visited; reopened on the next browse. */
    val lastFolder = context.appPrefs.data
        .map { it[lastFolderKey] ?: "" }
        .flowOn(Dispatchers.IO)

    suspend fun setLastFolder(path: String) {
        context.appPrefs.edit { it[lastFolderKey] = path }
    }

    val history = context.sessions.data.map { prefs ->
        prefs.asMap().mapNotNull { (key, raw) -> (raw as? String)?.let { EntryCodec.decode(key.name, it) } }
            .filter { it.visible }.sortedByDescending { it.opened }
    }.flowOn(Dispatchers.IO)

    suspend fun takeRecoveryNotice(): Boolean {
        if (context.sessions.data.first()[recoveryNotice] != true) return false
        var recovered = false
        context.sessions.edit { recovered = it.remove(recoveryNotice) == true }
        return recovered
    }

    suspend fun read(uri: String): Entry? = context.sessions.data.first()[key(uri)]?.let { EntryCodec.decode(uri, it) }

    suspend fun write(entry: Entry) {
        context.sessions.edit { it[key(entry.uri)] = EntryCodec.encode(entry) }
    }

    suspend fun forgetSettings(uri: String) = modify(uri) { it.copy(study = Study()) }

    suspend fun hide(uri: String) = modify(uri) { it.copy(visible = false) }

    private suspend fun modify(uri: String, update: (Entry) -> Entry) {
        context.sessions.edit { prefs ->
            prefs[key(uri)]?.let { prefs[key(uri)] = EntryCodec.encode(update(EntryCodec.decode(uri, it))) }
        }
    }

    /** Removes entries from the recent list while keeping each video's saved settings. */
    suspend fun clearHistory() {
        context.sessions.edit { prefs ->
            for ((k, raw) in prefs.asMap().toMap()) {
                if (raw !is String) continue
                val entry = EntryCodec.decode(k.name, raw)
                prefs[key(k.name)] = EntryCodec.encode(entry.copy(visible = false))
            }
        }
    }

    /** Full reset; also releases persistable URI grants acquired through the document picker. */
    suspend fun clearAll() {
        val stored = context.sessions.data.first().asMap().keys.map { it.name }
        context.sessions.edit { it.clear() }
        val granted = context.contentResolver.persistedUriPermissions.map { it.uri }.toSet()
        stored.map(Uri::parse).filter { it in granted }.forEach {
            try {
                context.contentResolver.releasePersistableUriPermission(it, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: SecurityException) {
                Log.w("DWindMotion", "Grant already revoked", e)
            }
        }
    }

    /** Verifies the file is still readable and resolves its display name without a path assumption. */
    fun resolve(uri: Uri): String {
        val resolver = context.contentResolver
        resolver.openFileDescriptor(uri, "r")?.use { } ?: throw java.io.FileNotFoundException()
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            val col = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (col >= 0 && it.moveToFirst()) it.getString(col) else null
        }
        return name ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
    }
}
