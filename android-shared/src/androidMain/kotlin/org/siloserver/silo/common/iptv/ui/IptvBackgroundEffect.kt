package org.siloserver.silo.common.iptv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Stops IPTV playback while the app is in the background: [onBackground] on
 * `ON_STOP` (another app, Home, screen off), [onForeground] on the `ON_START`
 * that follows. The players hold a network wake lock while they play, so
 * nothing may keep streaming once the screen is gone.
 */
@Composable
fun IptvBackgroundEffect(onBackground: () -> Unit, onForeground: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val stop by rememberUpdatedState(onBackground)
    val start by rememberUpdatedState(onForeground)
    DisposableEffect(lifecycleOwner) {
        var stopped = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    stopped = true
                    stop()
                }
                Lifecycle.Event.ON_START -> if (stopped) {
                    stopped = false
                    start()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}
