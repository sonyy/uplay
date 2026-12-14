package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistSearchTest {

    private fun media(url: String, title: String, uploader: String = "ch") =
        PlaylistEntry(videoUrl = url, title = title, uploader = uploader)

    private fun sample(): List<NamedPlaylist> = listOf(
        NamedPlaylist(
            id = "main", name = "-main playlist-",
            entries = listOf(
                media("u://a", "Alpha Song", "Alpha Channel"),
                media("u://b", "Beta Song")
            )
        ),
        NamedPlaylist(
            id = "p-rock", name = "Rock Classics",
            entries = listOf(
                media("u://c", "Hotel California"),
                media("u://d", "Alpha Rock", "Guitar Hero")
            )
        ),
        NamedPlaylist(
            id = "p-jazz", name = "Jazz Corner",
            entries = listOf(media("u://e", "Blue in Green"))
        )
    )

    @Test fun blankQueryReturnsNothing() {
        assertTrue(searchPlaylists(sample(), "   ").isEmpty())
        assertTrue(searchPlaylists(sample(), "").isEmpty())
    }

    @Test fun playlistNameMatchesCaseInsensitively() {
        val hits = searchPlaylists(sample(), "rock")
        val playlists = hits.filter { it.kind == PlaylistSearchHit.Kind.PLAYLIST }
        assertEquals(listOf("p-rock"), playlists.map { it.playlistId })
    }

    @Test fun mediaMatchCarriesPlaylistAndIndex() {
        val hits = searchPlaylists(sample(), "alpha")
        val mediaHits = hits.filter { it.kind == PlaylistSearchHit.Kind.MEDIA }
        // Alpha appears in main (index 0) and in Rock Classics (index 1).
        assertEquals(setOf("main", "p-rock"), mediaHits.map { it.playlistId }.toSet())
        val rock = mediaHits.first { it.playlistId == "p-rock" }
        assertEquals(1, rock.entryIndex)
        assertEquals("u://d", rock.entry?.videoUrl)
    }

    @Test fun uploaderIsSearchable() {
        val hits = searchPlaylists(sample(), "guitar hero")
        assertEquals(1, hits.count { it.kind == PlaylistSearchHit.Kind.MEDIA })
        assertEquals("u://d", hits.first { it.kind == PlaylistSearchHit.Kind.MEDIA }.entry?.videoUrl)
    }

    @Test fun playlistHitsComeBeforeMediaHits() {
        // "Jazz" matches the playlist name; media never matches here.
        val hits = searchPlaylists(sample(), "jazz")
        assertEquals(PlaylistSearchHit.Kind.PLAYLIST, hits.first().kind)
        // "Song" matches two media entries and no playlist.
        val mediaOnly = searchPlaylists(sample(), "song")
        assertTrue(mediaOnly.all { it.kind == PlaylistSearchHit.Kind.MEDIA })
    }

    @Test fun mediaOrderedByTitle() {
        val hits = searchPlaylists(sample(), "song").filter { it.kind == PlaylistSearchHit.Kind.MEDIA }
        assertEquals(listOf("Alpha Song", "Beta Song"), hits.map { it.entry?.title })
    }

    @Test fun noMatchReturnsEmpty() {
        assertTrue(searchPlaylists(sample(), "zzzz").isEmpty())
    }

    @Test fun duplicatesAcrossPlaylistsAreAllVisible() {
        val hits = searchPlaylists(sample(), "alpha").filter { it.kind == PlaylistSearchHit.Kind.MEDIA }
        // Same song copied into two playlists must show both destinations.
        assertEquals(2, hits.size)
    }
}
