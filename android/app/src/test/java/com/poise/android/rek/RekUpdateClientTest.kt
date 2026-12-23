package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class RekUpdateClientTest {
    @Test fun acceptsOnlyOfficialStableAssets() {
        assertTrue(RekUpdateClient.validAsset("v3.0", "REK-3.0.apk",
            "https://github.com/pedrowyu/rek-android/releases/download/v3.0/REK-3.0.apk"))
        assertFalse(RekUpdateClient.validAsset("v3.0-beta", "rek-3.0-beta.apk",
            "https://github.com/pedrowyu/rek-android/releases/download/v3.0-beta/rek-3.0-beta.apk"))
        assertFalse(RekUpdateClient.validAsset("v3.0", "rek-3.0.apk", "https://evil.example/rek-3.0.apk"))
        assertFalse(RekUpdateClient.validAsset("v3.0", "debug.apk", "https://github.com/pedrowyu/rek-android/releases/download/v3.0/debug.apk"))
    }
    @Test fun rejectsUntrustedRedirects() {
        assertTrue(RekUpdateClient.trustedDownload("https://release-assets.githubusercontent.com/github-production-release-asset/1"))
        assertFalse(RekUpdateClient.trustedDownload("https://github.com.evil.example/file"))
        assertFalse(RekUpdateClient.trustedDownload("http://github.com/file"))
        assertFalse(RekUpdateClient.trustedDownload("https://secret@github.com/file"))
    }
}
