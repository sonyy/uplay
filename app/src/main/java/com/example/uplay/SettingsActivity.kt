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
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope
import java.io.File

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: SharedPreferences
    private var currentUri: Uri? = null
    private var currentPath: String? = null
    private var batchTxtUri: Uri? = null
    private var batchDestUri: Uri? = null

    companion object {
        private const val PREFS_NAME = "uplay_settings"
        private const val KEY_SAVE_PATH_URI = "save_path_uri"
        private const val KEY_SAVE_PATH_STRING = "save_path_string"
        private const val KEY_SAVE_PATH_DISPLAY = "save_path_display"
        private const val REQUEST_PICK_FOLDER = 1001
        private const val REQUEST_PICK_SYNC_FOLDER = 1002
        private const val REQUEST_GOOGLE_SIGN_IN = 1003
        private const val REQUEST_PICK_BATCH_TXT = 1004
        private const val REQUEST_PICK_BATCH_DEST = 1005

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
        binding.switchAutoSavePrefetch.isChecked = NetworkPolicy.autoSavePrefetch(this)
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
        binding.switchAutoSavePrefetch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(NetworkPolicy.KEY_AUTO_SAVE_PREFETCH, checked).apply()
        }
        setupClickListeners()
        setupDriveSyncUi()

        lifecycleScope.launch {
            PlaybackStateHolder.state.collect { st -> binding.playerPanel.bind(st) }
        }
        lifecycleScope.launch {
            PlaybackStateHolder.progress.collect { p -> binding.playerPanel.bindProgress(p) }
        }
        lifecycleScope.launch {
            TxtBatchImporter.status.collect { st -> renderBatchStatus(st) }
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
        binding.btnPickBatchTxt.setOnClickListener { pickBatchTxt() }
        binding.btnPickBatchDest.setOnClickListener { pickBatchDest() }
        binding.btnStartBatchImport.setOnClickListener { startBatchImport() }
    }

    // ---- Google Drive sync (#197) ----
    private fun setupDriveSyncUi() {
        refreshDriveUi()
        binding.btnDriveLogin.setOnClickListener { startGoogleSignIn() }
        binding.btnDriveLogout.setOnClickListener { signOutGoogle() }
        binding.btnDrivePickLocal.setOnClickListener { pickSyncFolder() }
        binding.btnDriveSyncNow.setOnClickListener { syncNow() }
        binding.btnDrivePickFolder.setOnClickListener { pickDriveTargetFolder() }
    }

    private fun refreshDriveUi() {
        val email = DriveSyncPrefs.accountEmail(this)
        binding.tvDriveAccount.text = if (email != null) "Akun: $email" else "Belum login"
        binding.btnDriveLogin.visibility = if (email == null) View.VISIBLE else View.GONE
        binding.btnDriveLogout.visibility = if (email != null) View.VISIBLE else View.GONE
        binding.tvDriveTargetFolder.text = "Folder Drive: ${DriveSyncPrefs.driveRootName(this)}"

        val folders = DriveSyncPrefs.localFolders(this)
        binding.tvDriveFolders.text = if (folders.isEmpty()) "Folder lokal: Belum dipilih"
        else folders.joinToString("\n") { "Folder lokal: ${it.displayName.removePrefix("primary:").removePrefix("primary").trim(':').ifBlank { "Folder" }}" }
        val last = DriveSyncPrefs.lastSync(this)
        val err = DriveSyncPrefs.lastError(this)
        val lastText = if (last > 0L) {
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
            "Sync terakhir: ${fmt.format(java.util.Date(last))}" + if (err != null) "\nError: $err" else ""
        } else "Belum pernah sync"
        binding.tvDriveStatus.text = lastText
    }

    private fun startGoogleSignIn() {
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope("https://www.googleapis.com/auth/drive"))
            .build()
        val client = GoogleSignIn.getClient(this, gso)
        startActivityForResult(client.signInIntent, REQUEST_GOOGLE_SIGN_IN)
    }

    private fun signOutGoogle() {
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN).requestEmail().build()
        GoogleSignIn.getClient(this, gso).signOut().addOnCompleteListener {
            DriveSyncPrefs.setAccountEmail(this, null)
            refreshDriveUi()
            Toast.makeText(this, "Logout Google Drive", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDriveError(title: String, detail: String) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(detail)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun pickSyncFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_PICK_SYNC_FOLDER)
    }

    private fun pickRemoveSyncFolder() {
        val folders = DriveSyncPrefs.localFolders(this)
        if (folders.isEmpty()) { Toast.makeText(this, "Belum ada folder", Toast.LENGTH_SHORT).show(); return }
        val names = folders.map { it.displayName }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Hapus folder dari sync")
            .setItems(names) { _, which ->
                val f = folders[which]
                DriveSyncPrefs.removeLocalFolder(this, f.treeUri)
                refreshDriveUi()
                Toast.makeText(this, "Dihapus: ${f.displayName}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun pickDriveTargetFolder() {
        val email = DriveSyncPrefs.accountEmail(this)
        if (email == null) { Toast.makeText(this, "Login Google dulu", Toast.LENGTH_SHORT).show(); return }
        binding.btnDrivePickFolder.isEnabled = false
        lifecycleScope.launch {
            try {
                val token = DriveSyncWorker.getToken(this@SettingsActivity)
                val folders = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    DriveSyncManager(this@SettingsActivity).listFolders(token, "root")
                }
                val names = mutableListOf("My Drive (root)")
                val ids = mutableListOf("root")
                for ((id, name) in folders) { ids.add(id); names.add(name) }
                androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Pilih folder Drive")
                    .setItems(names.toTypedArray()) { _, which ->
                        DriveSyncPrefs.setDriveRoot(this@SettingsActivity, ids[which], names[which])
                        refreshDriveUi()
                        Toast.makeText(this@SettingsActivity, "Folder Drive: ${names[which]}", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Batal", null)
                    .show()
            } catch (e: Exception) {
                showDriveError("Gagal ambil folder Drive", e.message ?: e.toString())
            } finally {
                binding.btnDrivePickFolder.isEnabled = true
            }
        }
    }

    private var syncJob: kotlinx.coroutines.Job? = null

    private fun syncNow() {
        val email = DriveSyncPrefs.accountEmail(this)
        if (email == null) { Toast.makeText(this, "Login Google dulu", Toast.LENGTH_SHORT).show(); return }
        val folders = DriveSyncPrefs.localFolders(this)
        if (folders.isEmpty()) { Toast.makeText(this, "Pilih minimal 1 folder lokal", Toast.LENGTH_SHORT).show(); return }
        
        if (syncJob?.isActive == true) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Batalkan Sync?")
                .setMessage("Apakah Anda ingin membatalkan proses sinkronisasi yang sedang berjalan?")
                .setPositiveButton("Ya, Batalkan") { _, _ ->
                    syncJob?.cancel()
                    syncJob = null
                    refreshDriveUi()
                    binding.btnDriveSyncNow.text = "Sync Sekarang"
                    binding.tvDriveStatus.text = "Sync dibatalkan"
                    Toast.makeText(this, "Sync dibatalkan", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Tidak", null)
                .show()
            return
        }

        binding.btnDriveSyncNow.text = "Cancel sync"
        binding.tvDriveStatus.text = "Sync berjalan..."
        syncJob = lifecycleScope.launch {
            val report = try {
                DriveSyncWorker.runNow(this@SettingsActivity) { msg ->
                    runOnUiThread {
                        binding.tvDriveStatus.text = msg
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) {
                    SyncReport(errors = listOf("Sync dibatalkan pengguna"))
                } else {
                    SyncReport(errors = listOf((e::class.java.simpleName + ": " + (e.message ?: e.toString()))))
                }
            }
            syncJob = null
            refreshDriveUi()
            binding.btnDriveSyncNow.text = "Sync Sekarang"
            if (report.errors.any { it.contains("dibatalkan") }) {
            } else if (report.errors.isEmpty()) {
                Toast.makeText(this@SettingsActivity, "Sync selesai: ${report.summary()}", Toast.LENGTH_LONG).show()
            } else {
                showDriveError("Sync gagal / ada error", report.summary() + "\n\n" + report.errors.joinToString("\n"))
            }
        }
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

    // ---- Batch TXT -> YouTube -> MP3 import ----
    private fun pickBatchTxt() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "text/*", "application/octet-stream"))
        }
        startActivityForResult(intent, REQUEST_PICK_BATCH_TXT)
    }

    private fun pickBatchDest() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_PICK_BATCH_DEST)
    }

    private fun startBatchImport() {
        val txt = batchTxtUri
        if (txt == null) {
            Toast.makeText(this, "Pilih file TXT dulu", Toast.LENGTH_SHORT).show()
            return
        }
        val st = TxtBatchImporter.status.value
        if (st.running) {
            TxtBatchImporter.cancel()
            Toast.makeText(this, "Membatalkan...", Toast.LENGTH_SHORT).show()
            return
        }
        val dest = batchDestUri
        if (dest == null) {
            Toast.makeText(this, "Folder tujuan belum dipilih, pakai lokasi simpan default", Toast.LENGTH_SHORT).show()
        }
        TxtBatchImporter.start(this, txt, dest)
    }

    private fun renderBatchStatus(st: TxtBatchImporter.Status) {
        binding.tvBatchImportStatus.text = "Status: ${st.message}" + if (st.total > 0) " (${st.done}/${st.total})" else ""
        binding.btnStartBatchImport.text = if (st.running) "Batalkan" else "Mulai Download + Convert MP3"
        binding.btnPickBatchTxt.isEnabled = !st.running
        binding.btnPickBatchDest.isEnabled = !st.running
        if (st.errors.isNotEmpty() && !st.running) {
            binding.tvBatchImportStatus.text = binding.tvBatchImportStatus.text.toString() + "\nGagal: ${st.errors.size} (lihat log crash)"
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PICK_FOLDER && resultCode == Activity.RESULT_OK) {
            data?.data?.let { uri ->
                persistUriPermission(uri)
                savePath(uri)
            }
        } else if (requestCode == REQUEST_PICK_SYNC_FOLDER && resultCode == Activity.RESULT_OK) {
            data?.data?.let { uri ->
                persistUriPermission(uri)
                val name = (getFolderDisplayName(uri) ?: uri.lastPathSegment ?: "Folder").removePrefix("primary:").removePrefix("primary").trim(':').ifBlank { "Folder" }
                val folder = SyncFolder(uri.toString(), name)
                DriveSyncPrefs.setLocalFolders(this, listOf(folder))
                Toast.makeText(this, "Folder sync diset: $name", Toast.LENGTH_SHORT).show()
                refreshDriveUi()
            }
        } else if (requestCode == REQUEST_GOOGLE_SIGN_IN) {
            val task = GoogleSignIn.getSignedInAccountFromIntent(data)
            try {
                val account = task.result
                val email = account?.email
                if (email != null) {
                    DriveSyncPrefs.setAccountEmail(this, email)
                    Toast.makeText(this, "Login: $email", Toast.LENGTH_SHORT).show()
                } else {
                    showDriveError("Login gagal", "Email kosong (akun tidak mengembalikan email).")
                }
            } catch (e: Exception) {
                val detail = if (e is com.google.android.gms.common.api.ApiException)
                    "Code ${e.statusCode}: ${e.status.statusMessage ?: e.status.toString()}\n${e.message ?: ""}"
                else (e::class.java.simpleName + ": " + (e.message ?: e.toString()))
                showDriveError("Login Google gagal", detail)
            }
            refreshDriveUi()
        } else if (requestCode == REQUEST_PICK_BATCH_TXT && resultCode == Activity.RESULT_OK) {
            data?.data?.let { uri ->
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                batchTxtUri = uri
                val name = getFileDisplayName(uri) ?: uri.lastPathSegment ?: "file.txt"
                binding.tvBatchTxtPath.text = name
                Toast.makeText(this, "TXT dipilih: $name", Toast.LENGTH_SHORT).show()
            }
        } else if (requestCode == REQUEST_PICK_BATCH_DEST && resultCode == Activity.RESULT_OK) {
            data?.data?.let { uri ->
                persistUriPermission(uri)
                batchDestUri = uri
                val name = (getFolderDisplayName(uri) ?: uri.lastPathSegment ?: "Folder").removePrefix("primary:").removePrefix("primary").trim(':').ifBlank { "Folder" }
                binding.tvBatchDestPath.text = name
                Toast.makeText(this, "Folder tujuan: $name", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun getFileDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        } catch (_: Exception) { null }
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