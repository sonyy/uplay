package com.example.uplay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import android.view.animation.AnimationUtils
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.core.content.ContextCompat
import com.example.uplay.databinding.ActivitySettingsBinding
import java.io.File

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: SharedPreferences
    private var currentUri: Uri? = null
    private var currentPath: String? = null

    companion object {
        private const val PREFS_NAME = "uplay_settings"
        private const val KEY_SAVE_PATH_URI = "save_path_uri"
        private const val KEY_SAVE_PATH_STRING = "save_path_string"
        private const val KEY_SAVE_PATH_DISPLAY = "save_path_display"
        private const val REQUEST_PICK_FOLDER = 1001

        fun getSavePathUri(context: Context): Uri? {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val uriString = prefs.getString(KEY_SAVE_PATH_URI, null)
            return if (uriString != null) Uri.parse(uriString) else null
        }

        fun getSavePathDisplay(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return prefs.getString(KEY_SAVE_PATH_DISPLAY, "Default (Downloads/Uplay)") ?: "Default (Downloads/Uplay)"
        }

        fun getSavePathForWrite(context: Context): File? {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val pathString = prefs.getString(KEY_SAVE_PATH_STRING, null)
            return if (!pathString.isNullOrBlank()) File(pathString) else null
        }

        fun hasCustomSavePath(context: Context): Boolean {
            return getSavePathUri(context) != null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(false)
        binding.btnHeaderHome.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
            overridePendingTransition(0, 0)
            finish()
        }
        binding.btnHeaderPlaylist.setOnClickListener {
            startActivity(Intent(this, PlaylistActivity::class.java))
            overridePendingTransition(0, 0)
        }
        binding.btnHeaderConvert.setOnClickListener {
            startActivity(Intent(this, DownloadHistoryActivity::class.java))
            overridePendingTransition(0, 0)
        }
        binding.btnHeaderSettings.setOnClickListener { /* already here */ }

        loadCurrentPath()
        binding.switchMobileData.isChecked = NetworkPolicy.allowMobileData(this)
        binding.btnClearSearchHistory.setOnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Hapus semua riwayat?")
                .setMessage("Semua kata kunci pencarian yang tersimpan akan dihapus.")
                .setPositiveButton("Hapus") { _, _ ->
                    com.example.uplay.download.HistoryStore.clearSearch(this)
                    Toast.makeText(this, "Riwayat pencarian dihapus", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Batal", null)
                .show()
        }
        binding.switchMobileData.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(NetworkPolicy.KEY_ALLOW_MOBILE_DATA, checked).apply()
        }
        setupClickListeners()

        lifecycleScope.launch {
            PlaybackStateHolder.state.collect { st -> binding.playerPanel.bind(st) }
        }
        lifecycleScope.launch {
            PlaybackStateHolder.progress.collect { p -> binding.playerPanel.bindProgress(p) }
        }

        findViewById<View>(R.id.contentContainer).startAnimation(
            AnimationUtils.loadAnimation(this, R.anim.slide_in_bottom)
        )
    }

    private fun loadCurrentPath() {
        val display = prefs.getString(KEY_SAVE_PATH_DISPLAY, "Default (Downloads/Uplay)")
        binding.tvCurrentPath.text = display
        binding.tvCurrentPath.setTextColor(ContextCompat.getColor(this, if (hasCustomSavePath(this)) android.R.color.white else android.R.color.darker_gray))

        val uriString = prefs.getString(KEY_SAVE_PATH_URI, null)
        binding.btnClearPath.visibility = if (uriString != null) View.VISIBLE else View.GONE
    }

    private fun setupClickListeners() {
        binding.btnPickFolder.setOnClickListener { pickFolder() }
        binding.btnClearPath.setOnClickListener { clearCustomPath() }
    }

    private fun pickFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, getInitialUri())
            }
        }
        startActivityForResult(intent, REQUEST_PICK_FOLDER)
    }

    private fun getInitialUri(): Uri {
        val extDir = getExternalFilesDir(null)
        return if (extDir != null) Uri.fromFile(extDir) else DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Download")
    }

    private fun clearCustomPath() {
        prefs.edit()
            .remove(KEY_SAVE_PATH_URI)
            .remove(KEY_SAVE_PATH_STRING)
            .remove(KEY_SAVE_PATH_DISPLAY)
            .apply()
        loadCurrentPath()
        Toast.makeText(this, "Lokasi simpan dikembalikan ke default", Toast.LENGTH_SHORT).show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PICK_FOLDER && resultCode == Activity.RESULT_OK) {
            data?.data?.let { uri ->
                persistUriPermission(uri)
                savePath(uri)
            }
        }
    }

    private fun persistUriPermission(uri: Uri) {
        val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        contentResolver.takePersistableUriPermission(uri, takeFlags)
    }

    private fun savePath(uri: Uri) {
        val relPath = relativePathOf(uri)
        val displayName = when {
            relPath != null && "/" in relPath -> "/$relPath"
            relPath != null -> "/$relPath"
            else -> getFolderDisplayName(uri) ?: "Folder terpilih"
        }
        val filePath = getPathFromUri(uri)

        prefs.edit()
            .putString(KEY_SAVE_PATH_URI, uri.toString())
            .putString(KEY_SAVE_PATH_DISPLAY, displayName)
            .putString(KEY_SAVE_PATH_STRING, filePath ?: "")
            .apply()

        loadCurrentPath()
        Toast.makeText(this, "Lokasi simpan disetel: $displayName", Toast.LENGTH_SHORT).show()
    }

    private fun relativePathOf(uri: Uri): String? {
        return try {
            val treeId = DocumentsContract.getTreeDocumentId(uri)
            if (treeId.startsWith("primary:")) treeId.substringAfter("primary:").trim('/') else null
        } catch (_: Exception) { null }
    }

    private fun getFolderDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (nameIndex >= 0) cursor.getString(nameIndex) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun getPathFromUri(uri: Uri): String? {
        return try {
            val path = DocumentsContract.getTreeDocumentId(uri)
            if (path.startsWith("primary:")) {
                val relativePath = path.substringAfter("primary:")
                File(android.os.Environment.getExternalStorageDirectory(), relativePath).absolutePath
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }

    }
}