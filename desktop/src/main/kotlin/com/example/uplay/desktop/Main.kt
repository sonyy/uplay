package com.example.uplay.desktop

import com.example.uplay.extractor.Extractor

fun main() {
    try {
        Extractor.init()
        val result = Extractor.search("never gonna give you up")
        println("Search results: ${result.items.size}")
        val first = result.items.firstOrNull()
        if (first != null) {
            println("First title: ${first.name}")
            println("First url: ${first.url}")
        }
        val firstUrl = first?.url
        if (firstUrl != null) {
            val stream = Extractor.getStream(firstUrl)
            println("Audio stream count: ${stream.audios.size}")
        }
    } catch (t: Throwable) {
        t.printStackTrace()
        kotlin.system.exitProcess(1)
    }
}