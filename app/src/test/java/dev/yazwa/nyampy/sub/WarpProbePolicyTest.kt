package dev.yazwa.nyampy.sub

import dev.yazwa.nyampy.db.ProfileEntity
import dev.yazwa.nyampy.db.ProfileType
import dev.yazwa.nyampy.db.WARP_SUBSCRIPTION_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WarpProbePolicyTest {
    private fun warp(key: String) = ProfileEntity(
        id = key,
        subscriptionId = WARP_SUBSCRIPTION_ID,
        type = ProfileType.WIREGUARD,
        wgSecretKey = key,
    )

    @Test
    fun `only WARP wireguard rows are keyed`() {
        val live = warp("account-a")
        val vless = ProfileEntity(
            id = "vless",
            subscriptionId = "sub",
            type = ProfileType.VLESS,
        )

        assertEquals("account-a", WarpProbePolicy.accountKey(live))
        assertNull(WarpProbePolicy.accountKey(vless))
    }

    @Test
    fun `only a previously working WARP row gets the second attempt`() {
        val working = warp("account-a").copy(testDelayMillis = 52)
        val neverWorked = warp("account-b")
        val vless = ProfileEntity(
            id = "vless",
            subscriptionId = "sub",
            type = ProfileType.VLESS,
            testDelayMillis = 42,
        )

        assertTrue(WarpProbePolicy.shouldRetry(working))
        assertFalse(WarpProbePolicy.shouldRetry(neverWorked))
        assertFalse(WarpProbePolicy.shouldRetry(vless))
        assertEquals(5_000L, WarpProbePolicy.RETRY_TIMEOUT_MILLIS)
    }

    @Test
    fun `WARP gets room for the wireguard retransmit`() {
        val warp = warp("account-a")
        val vless = ProfileEntity(id = "vless", subscriptionId = null, type = ProfileType.VLESS)

        assertEquals(10_000L, WarpProbePolicy.timeoutMillis(warp))
        assertEquals(5_000L, WarpProbePolicy.timeoutMillis(vless))
        assertEquals(7_000L, WarpProbePolicy.timeoutMillis(vless, defaultMillis = 7_000L))
    }
}
