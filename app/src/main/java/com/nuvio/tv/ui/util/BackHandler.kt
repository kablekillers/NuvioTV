package com.nuvio.tv.ui.util

import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Back button handler for the whole app, used instead of androidx.activity.compose.BackHandler.
 *
 * The newer androidx BackHandler (with BackHandlerDispatcherCompat) closed the app on a Fire TV
 * Stick 4K Max when a song was played: "ExternalSyntheticLambda cannot be cast to
 * BackHandlerDispatcherCompat" inside BackHandler while the Now Playing screen recomposed. This is
 * the classic, simple version: one OnBackPressedCallback on the activity's (or dialog's) back
 * dispatcher, enabled or disabled as [enabled] changes, newest handler first.
 */
@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val currentOnBack by rememberUpdatedState(onBack)
    val callback = remember {
        object : OnBackPressedCallback(enabled) {
            override fun handleOnBackPressed() {
                currentOnBack()
            }
        }
    }
    SideEffect { callback.isEnabled = enabled }
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(dispatcher, lifecycleOwner) {
        dispatcher?.addCallback(lifecycleOwner, callback)
        onDispose { callback.remove() }
    }
}
