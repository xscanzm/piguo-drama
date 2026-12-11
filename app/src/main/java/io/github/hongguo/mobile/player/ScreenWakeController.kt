// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Reference-counted screen-wake coordinator so multiple VerticalPager players
 * can never stomp each other's wake state or leak FLAG_KEEP_SCREEN_ON when paused.
 */
class ScreenWakeController {
    private val lock = Any()
    private val activeTokens = HashSet<String>()
    private val _keepScreenOn = MutableStateFlow(false)
    val keepScreenOn: StateFlow<Boolean> = _keepScreenOn.asStateFlow()

    fun setActive(token: String, active: Boolean) {
        if (token.isBlank()) return
        synchronized(lock) {
            if (active) {
                activeTokens.add(token)
            } else {
                activeTokens.remove(token)
            }
            _keepScreenOn.value = activeTokens.isNotEmpty()
        }
    }

    fun clearAll() {
        synchronized(lock) {
            activeTokens.clear()
            _keepScreenOn.value = false
        }
    }
}
