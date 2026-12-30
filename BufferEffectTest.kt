package com.advancediptv.app

import androidx.media3.common.Timeline
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import com.advancediptv.app.player.*
import org.junit.Assert.*
import org.junit.Test

/** Proves that the user's buffer settings change the real Media3 LoadControl decisions. */
class BufferEffectTest {
    private fun params(bufferedMs: Long, rebuffering: Boolean) = LoadControl.Parameters(
        PlayerId.UNSET, Timeline.EMPTY, MediaSource.MediaPeriodId(Any()), 0, bufferedMs * 1000, 1f, true, rebuffering, androidx.media3.common.C.TIME_UNSET)

    private fun prepared(l: LoadControl) = l.also { it.onPrepared(PlayerId.UNSET) }  // what ExoPlayer does before playback
    private fun lc(id: String) = prepared(BufferManager.loadControl(BufferProfiles.preset(id)!!.copy(targetBytes = BufferManager.targetBytesFor(256))))

    @Test fun start_threshold_differs_per_profile() {
        assertTrue("fast starts at 1.5s", lc(BufferProfiles.FAST).shouldStartPlayback(params(1500, false)))
        assertFalse("stable needs 5s", lc(BufferProfiles.STABLE).shouldStartPlayback(params(1500, false)))
        assertTrue(lc(BufferProfiles.STABLE).shouldStartPlayback(params(5500, false)))
        assertFalse("weak needs 8s", lc(BufferProfiles.WEAK).shouldStartPlayback(params(5500, false)))
        assertTrue(lc(BufferProfiles.WEAK).shouldStartPlayback(params(8500, false)))
    }

    @Test fun rebuffer_threshold_is_applied() {
        assertFalse(lc(BufferProfiles.BALANCED).shouldStartPlayback(params(3000, true)))   // needs 5s after an underrun
        assertTrue(lc(BufferProfiles.BALANCED).shouldStartPlayback(params(5200, true)))
        assertTrue(lc(BufferProfiles.FAST).shouldStartPlayback(params(2200, true)))        // needs only 2s
    }

    @Test fun custom_values_flow_through_unchanged() {
        val c = BufferProfiles.sanitize(BufferConfig(20000, 40000, 3000, 7000, 10000, "reconnect", 2)).copy(targetBytes = BufferManager.targetBytesFor(256)) // the app always sets a byte cap
        val l = prepared(BufferManager.loadControl(c))
        assertFalse(l.shouldStartPlayback(params(2900, false))); assertTrue(l.shouldStartPlayback(params(3100, false)))
        assertFalse(l.shouldStartPlayback(params(6900, true))); assertTrue(l.shouldStartPlayback(params(7100, true)))
    }
}
