// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.player

enum class PlayerPageRole {
    INACTIVE,
    HOT_STANDBY,
    ACTIVE
}

internal fun resolveStandbyTargetPage(
    currentPage: Int,
    pageCount: Int,
    currentPageOffsetFraction: Float,
    allowStandby: Boolean
): Int? {
    if (!allowStandby || pageCount <= 1 || currentPage !in 0 until pageCount) return null
    return if (currentPageOffsetFraction < -0.02f && currentPage > 0) {
        currentPage - 1
    } else if (currentPage + 1 < pageCount) {
        currentPage + 1
    } else {
        null
    }
}

internal fun resolvePlayerPageRole(
    page: Int,
    activePage: Int,
    standbyPage: Int?,
    routePlaybackAllowed: Boolean,
    allowStandby: Boolean
): PlayerPageRole {
    if (!routePlaybackAllowed) return PlayerPageRole.INACTIVE
    if (page == activePage) return PlayerPageRole.ACTIVE
    if (allowStandby && standbyPage != null && page == standbyPage) return PlayerPageRole.HOT_STANDBY
    return PlayerPageRole.INACTIVE
}

internal fun shouldRequestAudioFocus(role: PlayerPageRole): Boolean = role == PlayerPageRole.ACTIVE

internal fun effectivePlaybackVolume(role: PlayerPageRole, sleepVolumeMultiplier: Float): Float =
    if (role == PlayerPageRole.ACTIVE) sleepVolumeMultiplier.coerceIn(0f, 1f) else 0f

internal fun isForegroundSafeToPreload(
    isLoading: Boolean,
    hasError: Boolean,
    isUserPaused: Boolean,
    isLocalFile: Boolean,
    firstFrameRendered: Boolean,
    bufferedAheadMs: Long
): Boolean {
    if (isUserPaused || hasError || isLocalFile) return true
    if (isLoading) return false
    return firstFrameRendered && bufferedAheadMs >= 3_500L
}
