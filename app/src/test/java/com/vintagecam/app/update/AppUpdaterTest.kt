package com.vintagecam.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.security.MessageDigest

class AppUpdaterTest {

    @Test
    fun versionCodeComesFromTheTag() {
        assertEquals(57, AppUpdater.versionCodeOfTag("build-57"))
        assertEquals(3, AppUpdater.versionCodeOfTag("v1.0.3 "))
        assertNull(AppUpdater.versionCodeOfTag("latest"))
    }

    @Test
    fun onlyARealSha256IsKept() {
        val sha = "A".repeat(64)
        assertEquals("a".repeat(64), AppUpdater.normalizeSha256("  $sha\n"))
        assertNull(AppUpdater.normalizeSha256(""))
        assertNull(AppUpdater.normalizeSha256(null))
        assertNull(AppUpdater.normalizeSha256("a".repeat(63)))
        assertNull(AppUpdater.normalizeSha256("g".repeat(64)))
    }

    @Test
    fun hexMatchesSha256sum() {
        // what `sha256sum` prints for "abc", as CI writes it into version.json
        val digest = MessageDigest.getInstance("SHA-256").digest("abc".toByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", AppUpdater.hex(digest))
    }
}
