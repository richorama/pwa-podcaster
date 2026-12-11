package com.richorama.podcaster

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

internal object UpdateChecker {
    private const val RELEASES_URL = "https://api.github.com/repos/richorama/pwa-podcaster/releases"

    fun latestVersion(): String {
        val connection = URL("$RELEASES_URL?per_page=30").openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "Podcaster-Android")
        try {
            check(connection.responseCode == 200) { "Update check failed (HTTP ${connection.responseCode})" }
            val releases = org.json.JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
            var latest: String? = null
            for (index in 0 until releases.length()) {
                val release: JSONObject = releases.getJSONObject(index)
                if (release.optBoolean("draft") || release.optBoolean("prerelease")) continue
                val version = release.optString("tag_name").removePrefix("android-v")
                if (!release.optString("tag_name").startsWith("android-v") || parseVersion(version) == null) continue
                if (latest == null || isNewerVersion(version, latest)) latest = version
            }
            return latest ?: error("No Android release found")
        } finally {
            connection.disconnect()
        }
    }

    fun isNewerVersion(candidate: String, current: String): Boolean {
        val a = parseVersion(candidate) ?: return false
        val b = parseVersion(current) ?: return false
        for (index in 0 until maxOf(a.size, b.size)) {
            val comparison = a.getOrElse(index) { 0 }.compareTo(b.getOrElse(index) { 0 })
            if (comparison != 0) return comparison > 0
        }
        return false
    }

    private fun parseVersion(version: String): List<Int>? {
        if (!version.matches(Regex("""\d+(\.\d+)*"""))) return null
        return version.split(".").map { it.toIntOrNull() ?: return null }
    }
}
