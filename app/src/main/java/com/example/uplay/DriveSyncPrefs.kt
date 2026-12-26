package com.example.uplay

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

data class SyncFolder(val treeUri: String, val displayName: String)

object DriveSyncPrefs {
    private const val PREF = "uplay_drive_sync"
    private const val KEY_ACCOUNT_EMAIL = "account_email"
    private const val KEY_DRIVE_ROOT_ID = "drive_root_id"
    private const val KEY_DRIVE_ROOT_NAME = "drive_root_name"
    private const val KEY_LOCAL_FOLDERS = "local_folders"
    private const val KEY_LAST_SYNC = "last_sync"
    private const val KEY_LAST_ERROR = "last_error"
    private const val KEY_STATE_PREFIX = "sync_state_" // + folderUri hash

    private fun prefs(context: Context) = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun accountEmail(context: Context): String? = prefs(context).getString(KEY_ACCOUNT_EMAIL, null)?.takeIf { it.isNotBlank() }
    fun setAccountEmail(context: Context, email: String?) { prefs(context).edit().putString(KEY_ACCOUNT_EMAIL, email).apply() }

    fun driveRootId(context: Context): String = prefs(context).getString(KEY_DRIVE_ROOT_ID, null) ?: "root"
    fun driveRootName(context: Context): String = prefs(context).getString(KEY_DRIVE_ROOT_NAME, null) ?: "My Drive (root)"
    fun setDriveRoot(context: Context, id: String, name: String) {
        prefs(context).edit().putString(KEY_DRIVE_ROOT_ID, id).putString(KEY_DRIVE_ROOT_NAME, name).apply()
    }

    fun localFolders(context: Context): List<SyncFolder> {
        val raw = prefs(context).getString(KEY_LOCAL_FOLDERS, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val out = ArrayList<SyncFolder>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val uri = o.optString("uri").trim()
            if (uri.isEmpty()) continue
            out.add(SyncFolder(uri, o.optString("name").ifBlank { uri }))
        }
        return out
    }

    fun setLocalFolders(context: Context, folders: List<SyncFolder>) {
        val arr = JSONArray()
        folders.forEach { f -> arr.put(JSONObject().put("uri", f.treeUri).put("name", f.displayName)) }
        prefs(context).edit().putString(KEY_LOCAL_FOLDERS, arr.toString()).apply()
    }

    fun addLocalFolder(context: Context, folder: SyncFolder) {
        val list = localFolders(context).toMutableList()
        if (list.none { it.treeUri == folder.treeUri }) {
            list.add(folder)
            setLocalFolders(context, list)
        }
    }

    fun removeLocalFolder(context: Context, treeUri: String) {
        setLocalFolders(context, localFolders(context).filterNot { it.treeUri == treeUri })
    }

    fun lastSync(context: Context): Long = prefs(context).getLong(KEY_LAST_SYNC, 0L)
    fun setLastSync(context: Context, ts: Long) { prefs(context).edit().putLong(KEY_LAST_SYNC, ts).apply() }
    fun lastError(context: Context): String? = prefs(context).getString(KEY_LAST_ERROR, null)?.takeIf { it.isNotBlank() }
    fun setLastError(context: Context, msg: String?) { prefs(context).edit().putString(KEY_LAST_ERROR, msg).apply() }

    private fun stateKey(folderUri: String): String {
        val bytes = java.security.MessageDigest.getInstance("SHA-1")
            .digest(folderUri.toByteArray(Charsets.UTF_8))
        val hex = bytes.joinToString("") { "%02x".format(it) }
        return KEY_STATE_PREFIX + hex
    }

    fun loadState(context: Context, folderUri: String): MutableMap<String, SyncStateEntry> {
        val raw = prefs(context).getString(stateKey(folderUri), "{}") ?: "{}"
        val obj = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        val out = mutableMapOf<String, SyncStateEntry>()
        for (k in obj.keys()) {
            val o = obj.optJSONObject(k) ?: continue
            out[k] = SyncStateEntry(
                path = k,
                localSize = o.optLong("ls", -1L),
                localMtime = o.optLong("lm", -1L),
                remoteId = o.optString("rid").takeIf { it.isNotBlank() && it != "null" },
                remoteMtime = o.optLong("rm", -1L),
                remoteSize = o.optLong("rs", -1L)
            )
        }
        return out
    }

    fun saveState(context: Context, folderUri: String, state: Map<String, SyncStateEntry>) {
        val obj = JSONObject()
        for ((k, v) in state) {
            obj.put(k, JSONObject().apply {
                put("ls", v.localSize); put("lm", v.localMtime)
                put("rid", v.remoteId); put("rm", v.remoteMtime); put("rs", v.remoteSize)
            })
        }
        prefs(context).edit().putString(stateKey(folderUri), obj.toString()).apply()
    }
}
