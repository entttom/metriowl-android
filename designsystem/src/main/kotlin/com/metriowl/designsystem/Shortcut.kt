package com.metriowl.designsystem

import androidx.compose.runtime.*
import androidx.compose.ui.input.key.Key

/** Register only while the matching destination is composed. A visible detail wins over its list. */
class Shortcuts {
    private val callbacks = mutableMapOf<Key, MutableList<() -> Unit>>()
    internal fun add(key: Key, handler: () -> Unit) {
        callbacks.getOrPut(key) { mutableListOf() }.add(handler)
    }
    internal fun remove(key: Key, handler: () -> Unit) {
        callbacks[key]?.remove(handler)
    }
    fun perform(key: Key): Boolean {
        val handler = callbacks[key]?.lastOrNull() ?: return false
        handler()
        return true
    }
}

val LocalShortcuts = staticCompositionLocalOf { Shortcuts() }

@Composable fun Shortcut(key: Key, enabled: Boolean = true, perform: () -> Unit) {
    val shortcuts = LocalShortcuts.current
    val current by rememberUpdatedState(perform)
    DisposableEffect(key, enabled, shortcuts) {
        val handler = { current() }
        if (enabled) shortcuts.add(key, handler)
        onDispose { shortcuts.remove(key, handler) }
    }
}
