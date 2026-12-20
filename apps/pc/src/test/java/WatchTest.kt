package ua.olex.pc

import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchTest {
    @Test fun onlyExplicitLimitedActionsFromTheCurrentOptIn() {
        for (label in listOf("Wake", "Mute", "Lock", "Dismiss")) {
            val tap = Intent(label).setIdentifier("41")
            assertTrue(Watch.allowed(41L, tap))
            assertFalse(Watch.allowed(0L, tap))
            assertFalse(Watch.allowed(42L, tap))
        }
        assertFalse(Watch.allowed(0L, Intent("Lock").setIdentifier("0")))
        assertFalse(Watch.allowed(41L, Intent("Wake")))
        assertFalse(Watch.allowed(41L, Intent("Restart").setIdentifier("41")))
        assertFalse(Watch.allowed(41L, Intent("Unlock").setIdentifier("41")))
    }
}
