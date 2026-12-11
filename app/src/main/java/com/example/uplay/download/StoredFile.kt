package com.example.uplay.download

import android.content.Context
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.example.uplay.SettingsActivity
import java.io.File

// Best-effort deletion of an exported download so "Hapus" in the history also frees storage,
// not just the history row. Tries MediaStore (by DATA path), the chosen SAF tree (by name),
// and finally a direct File delete.
object StoredFile {

    fun delete(context: Context, path: String) {
        if (path.isBlank()) return
        deleteViaMediaStore(context, path)
        deleteViaSafTree(context, path)
        runCatching {
            val f = File(path)
            if (f.exists()) f.delete()
        }
    }

    private fun deleteViaMediaStore(context: Context, path: String) {
        val resolver = context.contentResolver
        val collections = listOf(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            MediaStore.Files.getContentUri("external")
        )
        for (uri in collections) {
            runCatching {
                resolver.delete(uri, "${MediaStore.MediaColumns.DATA}=?", arrayOf(path))
            }
        }
    }

    private fun deleteViaSafTree(context: Context, path: String) {
        val tree = SettingsActivity.getSavePathUri(context) ?: return
        runCatching {
            DocumentFile.fromTreeUri(context, tree)?.findFile(File(path).name)?.delete()
        }
    }
}
