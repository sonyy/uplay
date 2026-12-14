package com.example.uplay

import java.util.Locale

/**
 * One row in the playlist-screen search results: either a playlist (by name) or a
 * media entry inside a playlist (by title/uploader). Pure data so the search logic
 * stays unit-testable without Android.
 */
data class PlaylistSearchHit(
    val kind: Kind,
    val playlistId: String,
    val playlistName: String,
    val entry: PlaylistEntry? = null,
    val entryIndex: Int = -1
) {
    enum class Kind { PLAYLIST, MEDIA }
}

/**
 * Search every playlist by name and every media entry by title/uploader.
 * Playlist hits come first (A-Z), then media hits ordered by title. A media hit
 * carries the playlist that owns it plus its index there, so the screen can jump
 * straight to the item. Blank queries return nothing.
 */
fun searchPlaylists(
    playlists: List<NamedPlaylist>,
    query: String,
    maxResults: Int = 100
): List<PlaylistSearchHit> {
    val needle = query.trim().lowercase(Locale.ROOT)
    if (needle.isEmpty() || maxResults <= 0) return emptyList()

    val ordered = playlists.sortedBy { it.name.lowercase(Locale.ROOT) }
    val playlistHits = ordered
        .filter { it.name.lowercase(Locale.ROOT).contains(needle) }
        .map { PlaylistSearchHit(PlaylistSearchHit.Kind.PLAYLIST, it.id, it.name) }

    val mediaHits = ordered.flatMap { playlist ->
        playlist.entries.mapIndexedNotNull { index, entry ->
            val title = entry.title.ifBlank { entry.videoUrl }
            if (title.lowercase(Locale.ROOT).contains(needle) ||
                entry.uploader.lowercase(Locale.ROOT).contains(needle)
            ) {
                PlaylistSearchHit(
                    kind = PlaylistSearchHit.Kind.MEDIA,
                    playlistId = playlist.id,
                    playlistName = playlist.name,
                    entry = entry,
                    entryIndex = index
                )
            } else {
                null
            }
        }
    }.sortedBy { it.entry?.title.orEmpty().lowercase(Locale.ROOT) }

    return (playlistHits + mediaHits).take(maxResults)
}
