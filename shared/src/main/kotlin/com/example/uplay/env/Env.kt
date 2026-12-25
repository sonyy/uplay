package com.example.uplay.env
import java.io.File
import java.io.InputStream

interface Env {
    fun prefs(name: String): KeyValueStore
    val paths: AppPaths
    val network: NetworkMonitor
    val saver: FileSaver
    val opener: ContentOpener
    fun crashLog(t: Throwable, where: String)
}
interface KeyValueStore {
    fun getString(key: String, default: String?): String?
    fun putString(key: String, value: String?)
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getInt(key: String, default: Int): Int
    fun putInt(key: String, value: Int)
}
interface AppPaths { val filesDir: File; val cacheDir: File }
interface NetworkMonitor { val isCellular: Boolean; val isUnmetered: Boolean }
interface FileSaver {
    fun write(src: File, displayName: String, mimeType: String): File
    fun writeToTree(treeUri: String, src: File, displayName: String,
                    mimeType: String, docId: String?): String?
}
interface ContentOpener { fun open(uri: String): InputStream? }