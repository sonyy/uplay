package com.example.uplay

// URL yang hilang dari map (download selesai) ikut dianggap berubah supaya
// progress bar-nya bisa disembunyikan; perbandingan nilai menahan update palsu.
fun progressDirtyIndices(
    old: Map<String, AudioPrefetcher.PrefetchProgress>,
    fresh: Map<String, AudioPrefetcher.PrefetchProgress>,
    items: List<PlaylistEntry>
): List<Int> = items.indices.filter { old[items[it].videoUrl] != fresh[items[it].videoUrl] }
