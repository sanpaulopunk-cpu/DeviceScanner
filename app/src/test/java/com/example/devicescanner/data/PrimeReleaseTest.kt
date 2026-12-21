package com.example.devicescanner.data

import org.junit.Assert.*
import org.junit.Test

class PrimeReleaseTest {
    private val digest = "sha256:" + "1".repeat(64)
    private fun release(tag: String = "prime-b720", preview: Boolean = true, draft: Boolean = false,
                        name: String = "PRIME-Test-b720.apk", hash: String = digest,
                        repo: String = PrimeRelease.REPO) =
        PrimeRelease.parse(tag, preview, draft, name,
            "https://github.com/$repo/releases/download/$tag/$name", hash)

    @Test fun pilotCanSeeOnlyItsOwnNewVersion() {
        val n = requireNotNull(release()).number
        assertTrue(n > requireNotNull(PrimeRelease.installed("1.0-b674")))
        assertEquals(720, PrimeRelease.installed("1.0-b720"))
        assertNull(PrimeRelease.installed("1.0-blocal"))
    }
    @Test fun stableServerAndDraftAreIgnored() {
        assertNull(release(tag = "b999"))
        assertNull(release(tag = "server-b999"))
        assertNull(release(preview = false))
        assertNull(release(draft = true))
        assertNull(release(name = "app-debug.apk"))
        assertNull(release(name = "PRIME-Server.exe"))
    }
    @Test fun mismatchedNamesUrlsAndDigestsAreIgnored() {
        assertNull(release(tag = "prime-b721"))
        assertNull(release(repo = "other/project"))
        assertNull(release(hash = ""))
        assertNull(release(hash = "sha256:0123"))
    }
}
