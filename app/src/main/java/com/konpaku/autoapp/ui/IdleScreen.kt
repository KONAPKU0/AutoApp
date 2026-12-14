package com.konpaku.autoapp.ui

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay

/** Preview and saver share one owner for system bars and screen-on flags. */
@Composable
internal fun FullscreenWindow() {
    val window = (LocalContext.current as Activity).window
    DisposableEffect(window) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        val behavior = bars.systemBarsBehavior
        val keep = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val alreadyOn = window.attributes.flags and keep != 0
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(keep)
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            bars.systemBarsBehavior = behavior
            if (!alreadyOn) window.clearFlags(keep)
        }
    }
}

@Composable
internal fun IdleScreen(game: String, status: String, black: Boolean, exit: () -> Unit) {
    val window = (LocalContext.current as Activity).window
    val leave by rememberUpdatedState(exit)
    var touch by remember { mutableIntStateOf(0) }
    var hint by remember { mutableStateOf(true) }
    BackHandler { leave() }
    DisposableEffect(window) {
        val previous = window.attributes.screenBrightness
        onDispose { window.attributes = window.attributes.apply { screenBrightness = previous } }
    }
    // Only adjust this window. Never write the system brightness or ask to unlock the phone.
    LaunchedEffect(window, touch) {
        hint = true
        window.attributes = window.attributes.apply { screenBrightness = .15f }
        delay(6000)
        hint = false
        window.attributes = window.attributes.apply { screenBrightness = .01f }
    }
    IdleClock(game, status, showInfo = !black || hint, hint = hint,
        modifier = Modifier
            .semantics { onClick("退出息屏挂机") { leave(); true } }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { touch++ }, onDoubleTap = { leave() })
            })
}
