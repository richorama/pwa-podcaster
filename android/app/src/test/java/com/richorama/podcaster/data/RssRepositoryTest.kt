package com.richorama.podcaster.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RssRepositoryTest {
    @Test
    fun parsesPodcastDurations() {
        assertEquals(5_400, RssRepository.parseDuration("1:30:00"))
        assertEquals(2_730, RssRepository.parseDuration("45:30"))
        assertEquals(120, RssRepository.parseDuration("120"))
        assertEquals(0, RssRepository.parseDuration("bad"))
    }

    @Test
    fun acceptsOnlyHttpFeedUrls() {
        assertEquals(
            "https://example.com/feed.xml",
            RssRepository.normalizeUrl(" https://example.com/feed.xml ")
        )
        assertThrows(IllegalArgumentException::class.java) {
            RssRepository.normalizeUrl("file:///tmp/feed.xml")
        }
    }

    @Test
    fun hashesAreStable() {
        assertEquals(
            RssRepository.sha256("episode"),
            RssRepository.sha256("episode")
        )
        assertEquals(32, RssRepository.sha256("episode").length)
    }
}
