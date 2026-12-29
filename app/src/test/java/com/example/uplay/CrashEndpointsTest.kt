package com.example.uplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashEndpointsTest {
    @Test
    fun blankEndpointYieldsNothing() {
        assertTrue(CrashReporter.buildEndpoints("").isEmpty())
        assertTrue(CrashReporter.buildEndpoints("   ").isEmpty())
    }

    @Test
    fun customPortGetsDefaultPortFallback() {
        assertEquals(
            listOf("http://1.2.3.4:3033", "http://1.2.3.4:80"),
            CrashReporter.buildEndpoints("http://1.2.3.4:3033")
        )
        assertEquals(
            listOf("https://crash.example:8443", "https://crash.example:443"),
            CrashReporter.buildEndpoints("https://crash.example:8443")
        )
    }

    @Test
    fun defaultPortYieldsSingleEndpoint() {
        assertEquals(
            listOf("http://1.2.3.4:80"),
            CrashReporter.buildEndpoints("http://1.2.3.4:80")
        )
        assertEquals(
            listOf("https://crash.example"),
            CrashReporter.buildEndpoints("https://crash.example")
        )
    }
}
