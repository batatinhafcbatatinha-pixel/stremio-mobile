package io.github.batatinha.stremio.store

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    @Test
    fun comparesVersionsByNumber() {
        assertTrue(Updates.newer("0.10.0", "0.9.1"))
        assertTrue(Updates.newer("v0.5", "0.4.9"))
        assertFalse(Updates.newer("0.4.0", "0.4.0"))
        assertFalse(Updates.newer("0.4", "0.4.0"))
        assertFalse(Updates.newer("0.3.9", "0.4.0"))
    }
}
