package com.anibox.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FnServerUrlTest {
    @Test
    fun normalizesUserInput() {
        assertEquals("http://192.168.1.10:5666", FnServerUrl.normalize("192.168.1.10：5666/v/"))
        assertEquals("https://nas.example.com", FnServerUrl.normalize("  \"https://nas.example.com/v/api\"  "))
        assertEquals("http://192.168.1.10", FnServerUrl.normalize("192.168.1.10"))
    }

    @Test
    fun detectsPrivateHostsForPortProbe() {
        assertTrue(FnServerUrl.isPrivateHost("192.168.5.4"))
        assertTrue(FnServerUrl.isPrivateHost("192.168.1.10"))
        assertTrue(FnServerUrl.isPrivateHost("nas.local"))
        assertFalse(FnServerUrl.isPrivateHost("nas.example.com"))
    }

    @Test
    fun splitsAbsoluteAndRelativeRedirects() {
        assertEquals(
            "http://192.168.1.10:17777" to "/v/api/v1/user/info",
            FnServerUrl.splitRedirect("http://192.168.1.10", "http://192.168.1.10:17777/v/api/v1/user/info"),
        )
        assertEquals(
            "https://demo.fnos.net" to "/v/api/v1/sys/config",
            FnServerUrl.splitRedirect("https://demo.fnos.net", "/v/api/v1/sys/config"),
        )
    }
}
