package com.example.uplay

// URL yang hilang dari map (download selesai) ikut dianggap berubah supaya
// progress bar-nya bisa disembunyikan; perbandingan nilai menahan update palsu.
fun progressDirtyIndices(
    old: Map<String, AudioPrefetcher.PrefetchProgress>,
    fresh: Map<String, AudioPrefetcher.PrefetchProgress>,
    items: List<PlaylistEntry>
): List<Int> = items.indices.filter { old[items[it].videoUrl] != fresh[items[it].videoUrl] }

// Item yang sudah punya file lokal (hasil convert/download/folder) atau progresnya
// sudah 100% tidak boleh menampilkan bar lagi, walau entri progres masih tertinggal.
fun progressForEntry(
    entry: PlaylistEntry,
    progress: Map<String, AudioPrefetcher.PrefetchProgress>
): AudioPrefetcher.PrefetchProgress? {
    if (!entry.localPath.isNullOrBlank() || !entry.localUri.isNullOrBlank()) return null
    val p = progress[entry.videoUrl] ?: return null
    if (p.total > 0 && p.downloaded >= p.total) return null
    return p
}
