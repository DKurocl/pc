package ua.olex.pc

import android.content.pm.ApplicationInfo
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CarAudioTest {
    @Test fun onlyOffersTheLiveSource() {
        assertTrue(liveAudioQuery(" Live PC audio "))
        assertTrue(liveAudioQuery(null))
        assertFalse(liveAudioQuery("unrelated track"))
    }

    @Test fun systemAndroidAutoMustOwnTheCallingUid() {
        val host = "com.google.android.projection.gearhead"
        assertTrue(autoHost(host, 15, 15, ApplicationInfo.FLAG_SYSTEM))
        assertTrue(autoHost(host, 15, 15, ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
        assertFalse(autoHost("other", 15, 15, ApplicationInfo.FLAG_SYSTEM))
        assertFalse(autoHost(host, 15, 16, ApplicationInfo.FLAG_SYSTEM))
        assertFalse(autoHost(host, 15, 15, 0))
    }

    @Test fun liveAudioRequiresANewAgentAndAnUnlockedSessionWithOutput() {
        val state = Json.state(File("../../protocol/fixtures/state.json").readText()).copy(version = AUDIO_AGENT)
        assertTrue(carCanPlay(state))
        assertFalse(carCanPlay(state.copy(version = "1.0.0")))
        assertFalse(carCanPlay(state.copy(sound = null)))
        assertFalse(carCanPlay(state.copy(signedIn = false)))
        assertFalse(carCanPlay(state.copy(logon = state.logon.copy(screen = LogonScreen.LOCKED))))
    }
}
