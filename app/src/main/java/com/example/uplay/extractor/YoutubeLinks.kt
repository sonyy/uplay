package com.example.uplay.extractor

/** Turns a pasted YouTube URL into the canonical watch URL, or null for plain text queries. */
object YoutubeLinks {
    private val ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val PATTERNS = listOf(
        Regex("""[?&]v=([A-Za-z0-9_-]{11})"""),
        Regex("""youtu\.be/([A-Za-z0-9_-]{11})"""),
        Regex("""/shorts/([A-Za-z0-9_-]{11})"""),
        Regex("""/live/([A-Za-z0-9_-]{11})"""),
        Regex("""/embed/([A-Za-z0-9_-]{11})""")
    )

    fun videoId(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty() || !text.contains("youtu", ignoreCase = true)) return null
        PATTERNS.forEach { re -> re.find(text)?.groupValues?.getOrNull(1)?.let { if (ID.matches(it)) return it } }
        return text.takeIf { ID.matches(it) }
    }

    fun watchUrl(raw: String): String? = videoId(raw)?.let { "https://www.youtube.com/watch?v=$it" }
}
