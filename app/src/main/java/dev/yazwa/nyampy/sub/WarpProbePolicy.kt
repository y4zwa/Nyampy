package dev.yazwa.nyampy.sub

import dev.yazwa.nyampy.db.ProfileEntity
import dev.yazwa.nyampy.db.ProfileType
import dev.yazwa.nyampy.db.WARP_SUBSCRIPTION_ID

/**
 * How the WARP group is probed. Every row carries the private key of the device it was
 * generated from; Cloudflare keys a session by that key, so two probes sharing one account
 * can steal each other's handshake. The group keeps several devices and the caller
 * serializes rows on one key, while rows on different keys may run in parallel. WARP also
 * gets a longer budget: WireGuard retransmits its handshake at about five seconds, exactly
 * where the normal five-second probe used to give up.
 */
internal object WarpProbePolicy {
    const val TIMEOUT_MILLIS = 10_000L
    const val RETRY_TIMEOUT_MILLIS = 5_000L

    /** The WARP device key behind [profile], or null for every profile that is not WARP. */
    fun accountKey(profile: ProfileEntity): String? =
        profile.takeIf {
            it.subscriptionId == WARP_SUBSCRIPTION_ID &&
                it.type == ProfileType.WIREGUARD &&
                it.wgSecretKey.isNotEmpty()
        }?.wgSecretKey

    /**
     * A failed first probe on a row that was already working is usually one lost UDP
     * handshake, not a dead endpoint. Those rows get one shorter second attempt; a row
     * that never answered does not, so a dead endpoint cannot double every sweep.
     */
    fun shouldRetry(profile: ProfileEntity): Boolean =
        accountKey(profile) != null && profile.testDelayMillis != null

    /** The probe budget: the WARP handshake needs room for its retransmit. */
    fun timeoutMillis(profile: ProfileEntity, defaultMillis: Long = 5_000L): Long =
        if (accountKey(profile) != null) TIMEOUT_MILLIS else defaultMillis
}
