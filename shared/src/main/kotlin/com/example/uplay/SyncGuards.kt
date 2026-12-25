package com.example.uplay

// fresh == null berarti folder tidak terbaca (grant hilang/provider error):
// isi playlist lama tidak boleh ditimpa, kalau tidak sync akan mengosongkannya.
fun shouldReplaceEntries(existing: List<String>, fresh: List<String>?): Boolean {
    if (fresh == null) return false
    return existing != fresh
}

fun docIdBelongsToRoot(rootDocId: String?, docId: String?): Boolean {
    if (docId.isNullOrBlank() || rootDocId.isNullOrBlank()) return false
    if (docId == rootDocId) return true
    if (!docId.startsWith(rootDocId)) return false
    return docId[rootDocId.length] == '/' || rootDocId.endsWith(':')
}
