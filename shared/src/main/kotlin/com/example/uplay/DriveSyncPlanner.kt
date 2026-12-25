package com.example.uplay

// Pure 2-way sync planning (no Android/IO). Used by DriveSyncManager.
// State tracks the last-seen snapshot per relative path so deletions propagate.
//
// Decision table (L=local now, R=remote now, S=state known):
//  L  R  S  -> action
//  y  n  n  -> UPLOAD (new local)
//  n  y  n  -> DOWNLOAD (new remote)
//  y  y  n  -> take newer by mtime (conflict, no baseline)
//  y  y  y  -> if local changed vs state -> UPLOAD; if remote changed -> DOWNLOAD; if both -> newer wins; if none -> NONE
//  y  n  y  -> local still exists, remote gone: if remote was known (in state) and local unchanged -> DELETE_LOCAL; if local changed -> UPLOAD (recreate)
//  n  y  y  -> remote still exists, local gone: if local was known and remote unchanged -> DELETE_REMOTE; if remote changed -> DOWNLOAD (recreate)
//  n  n  y  -> both gone, drop state

enum class SyncAction { UPLOAD, DOWNLOAD, DELETE_LOCAL, DELETE_REMOTE, NONE }

data class FileSnap(
    val path: String,
    val size: Long,
    val mtime: Long,
    val id: String? = null // drive file id for remote
)

data class SyncStateEntry(
    val path: String,
    val localSize: Long = -1L,
    val localMtime: Long = -1L,
    val remoteId: String? = null,
    val remoteMtime: Long = -1L,
    val remoteSize: Long = -1L
)

data class SyncDecision(val path: String, val action: SyncAction, val reason: String)

object DriveSyncPlanner {

    fun plan(
        local: Map<String, FileSnap>,
        remote: Map<String, FileSnap>,
        state: Map<String, SyncStateEntry>
    ): List<SyncDecision> {
        val allPaths = LinkedHashSet<String>()
        allPaths.addAll(local.keys)
        allPaths.addAll(remote.keys)
        allPaths.addAll(state.keys)

        val out = ArrayList<SyncDecision>(allPaths.size)
        for (path in allPaths.sorted()) {
            val l = local[path]
            val r = remote[path]
            val s = state[path]
            out.add(decide(path, l, r, s))
        }
        return out
    }

    internal fun decide(path: String, l: FileSnap?, r: FileSnap?, s: SyncStateEntry?): SyncDecision {
        if (l != null && r == null && s == null) return SyncDecision(path, SyncAction.UPLOAD, "new-local")
        if (l == null && r != null && s == null) return SyncDecision(path, SyncAction.DOWNLOAD, "new-remote")
        if (l != null && r != null && s == null) {
            if (l.size == r.size && l.mtime == r.mtime) {
                return SyncDecision(path, SyncAction.NONE, "already-identical")
            }
            return if (l.mtime >= r.mtime) SyncDecision(path, SyncAction.UPLOAD, "conflict-local-newer")
            else SyncDecision(path, SyncAction.DOWNLOAD, "conflict-remote-newer")
        }
        if (l != null && r != null && s != null) {
            val localChanged = changedLocal(l, s)
            val remoteChanged = changedRemote(r, s)
            return when {
                localChanged && !remoteChanged -> SyncDecision(path, SyncAction.UPLOAD, "local-changed")
                !localChanged && remoteChanged -> SyncDecision(path, SyncAction.DOWNLOAD, "remote-changed")
                localChanged && remoteChanged -> if (l.mtime >= r.mtime)
                    SyncDecision(path, SyncAction.UPLOAD, "both-changed-local-newer")
                else SyncDecision(path, SyncAction.DOWNLOAD, "both-changed-remote-newer")
                else -> SyncDecision(path, SyncAction.NONE, "in-sync")
            }
        }
        if (l != null && r == null && s != null) {
            // remote missing: was known. if local unchanged since state -> user deleted remote => delete local
            val localChanged = changedLocal(l, s)
            return if (!localChanged && s.remoteId != null) SyncDecision(path, SyncAction.DELETE_LOCAL, "remote-deleted")
            else SyncDecision(path, SyncAction.UPLOAD, "local-recreate")
        }
        if (l == null && r != null && s != null) {
            val remoteChanged = changedRemote(r, s)
            return if (!remoteChanged && s.localMtime >= 0L) SyncDecision(path, SyncAction.DELETE_REMOTE, "local-deleted")
            else SyncDecision(path, SyncAction.DOWNLOAD, "remote-recreate")
        }
        // l == null && r == null
        return SyncDecision(path, SyncAction.NONE, "gone")
    }

    private fun changedLocal(l: FileSnap, s: SyncStateEntry): Boolean {
        if (s.localMtime < 0L) return true
        return l.mtime != s.localMtime || l.size != s.localSize
    }

    private fun changedRemote(r: FileSnap, s: SyncStateEntry): Boolean {
        if (s.remoteMtime < 0L && s.remoteId == null) return true
        return r.mtime != s.remoteMtime || r.size != s.remoteSize || (s.remoteId != null && r.id != null && s.remoteId != r.id)
    }
}
