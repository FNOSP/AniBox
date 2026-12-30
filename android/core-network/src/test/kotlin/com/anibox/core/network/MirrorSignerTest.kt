package com.anibox.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorSignerTest {
    @Test
    fun `sign matches desktop rust and worker reference vectors`() {
        assertEquals(
            "JU0zyJ4IKLotzoGl4gx8GduBWyks1+ER+Q5OgnCxugA=",
            MirrorSigner.sign("test-secret", 1700000000L, "GET", "/3/search/tv?query=x&language=zh-CN", ""),
        )
        assertEquals(
            "exjT335uPOrrzb3wumi3KPU65vFBnaS6C1LYDH3vAgM=",
            MirrorSigner.sign("another", 1791866052L, "GET", "/img/t/p/w500/a.jpg", ""),
        )
    }

    @Test
    fun `tmdb mirror image signs with tmdb secret and degrades to official when blank`() {
        val url = "https://tmdb.690075.xyz/img/t/p/w500/poster.jpg"
        val withSecret = MirrorSigner.resolveMirrorImageRequest(url, tmdbSecret = "tmdb-sec", bgmSecret = "")
        assertNotNull(withSecret)
        assertEquals(url, withSecret!!.url)
        assertEquals("tmdb-sec", withSecret.signSecret)
        assertEquals("/img/t/p/w500/poster.jpg", withSecret.signPath)

        val withoutSecret = MirrorSigner.resolveMirrorImageRequest(url, tmdbSecret = "", bgmSecret = "bgm-sec")
        assertNotNull(withoutSecret)
        assertEquals("https://image.tmdb.org/t/p/w500/poster.jpg", withoutSecret!!.url)
        assertNull(withoutSecret.signSecret)
    }

    @Test
    fun `bgm mirror image signs with bgm secret and degrades to lain bgm tv when blank`() {
        val url = "https://bgm.690075.xyz/img/pic/cover/c/00/00/1.jpg?r=123"
        val withSecret = MirrorSigner.resolveMirrorImageRequest(url, tmdbSecret = "", bgmSecret = "bgm-sec")
        assertNotNull(withSecret)
        assertEquals(url, withSecret!!.url)
        assertEquals("bgm-sec", withSecret.signSecret)
        assertEquals("/img/pic/cover/c/00/00/1.jpg?r=123", withSecret.signPath)

        val withoutSecret = MirrorSigner.resolveMirrorImageRequest(url, tmdbSecret = "tmdb-sec", bgmSecret = "")
        assertNotNull(withoutSecret)
        assertEquals("https://lain.bgm.tv/pic/cover/c/00/00/1.jpg?r=123", withoutSecret!!.url)
        assertNull(withoutSecret.signSecret)
    }

    @Test
    fun `community image domain is rejected without bgm secret`() {
        val url = "https://img.690075.xyz/c/abc.jpg"
        assertNull(MirrorSigner.resolveMirrorImageRequest(url, tmdbSecret = "tmdb-sec", bgmSecret = ""))

        val withSecret = MirrorSigner.resolveMirrorImageRequest(url, tmdbSecret = "", bgmSecret = "bgm-sec")
        assertNotNull(withSecret)
        assertEquals("bgm-sec", withSecret!!.signSecret)
    }

    @Test
    fun `isOwnServiceUrl matches official domains only`() {
        assertTrue(MirrorSigner.isOwnServiceUrl("https://690075.xyz/api/rc/tv-pair/create"))
        assertTrue(MirrorSigner.isOwnServiceUrl("https://tmdb.690075.xyz/img/t/p/w500/a.jpg"))
        assertTrue(MirrorSigner.isOwnServiceUrl("https://fntv-gh-mirror.122983191.workers.dev/app/resolve"))
        assertFalse(MirrorSigner.isOwnServiceUrl("https://image.tmdb.org/t/p/w500/a.jpg"))
        assertFalse(MirrorSigner.isOwnServiceUrl("http://192.168.1.10:5666/v/api/v1/sys/img/a.jpg"))
    }
}
