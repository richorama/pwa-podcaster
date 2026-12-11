package com.richorama.podcaster

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    @Test fun comparesNumericVersionsRatherThanText() {
        assertTrue(UpdateChecker.isNewerVersion("1.0.10", "1.0.2"))
        assertTrue(UpdateChecker.isNewerVersion("1.1", "1.0.99"))
        assertFalse(UpdateChecker.isNewerVersion("1.0.2", "1.0.2"))
        assertFalse(UpdateChecker.isNewerVersion("1.0", "1.0.0"))
        assertFalse(UpdateChecker.isNewerVersion("1.0.1", "1.0.2"))
    }

    @Test fun ignoresMalformedVersions() {
        assertFalse(UpdateChecker.isNewerVersion("../1.2", "1.0"))
        assertFalse(UpdateChecker.isNewerVersion("1.2-beta", "1.0"))
        assertFalse(UpdateChecker.isNewerVersion("9999999999999999", "1.0"))
    }
}
