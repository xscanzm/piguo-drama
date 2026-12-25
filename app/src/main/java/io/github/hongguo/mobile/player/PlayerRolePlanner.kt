// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.player

internal fun isForegroundSafeToPreload(
    isLoading: Boolean,
    hasError: Boolean,
    isUserPaused: Boolean,
    isLocalFile: Boolean,
    firstFrameRendered: Boolean,
    bufferedAheadMs: Long,
    isBufferedToEnd: Boolean = false
): Boolean {
    if (isUserPaused || hasError || isLocalFile) return true
    if (isLoading) return false
    return firstFrameRendered && (isBufferedToEnd || bufferedAheadMs >= 3_500L)
}
