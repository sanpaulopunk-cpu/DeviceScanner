package com.example.devicescanner.data

internal data class PrimeRelease(val number: Int, val url: String, val digest: String) {
    companion object {
        const val REPO = "sanpaulopunk-cpu/DeviceScanner"
        private val tagPattern = Regex("prime-b([1-9][0-9]*)")
        private val versionPattern = Regex("-b([0-9]+)$")
        fun installed(version: String) = versionPattern.find(version)?.groupValues?.get(1)?.toIntOrNull()

        fun parse(tag: String, prerelease: Boolean, draft: Boolean,
                  file: String, url: String, digest: String): PrimeRelease? {
            if (!prerelease || draft) return null
            val n = tagPattern.matchEntire(tag)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            if (file != "PRIME-Test-b$n.apk") return null
            if (url != "https://github.com/$REPO/releases/download/$tag/$file") return null
            if (!Regex("sha256:[0-9a-f]{64}").matches(digest)) return null
            return PrimeRelease(n, url, digest)
        }
    }
}
