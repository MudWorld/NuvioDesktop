package com.nuvio.app.features.player

/**
 * Swift entry point for iPad Magic Keyboard / hardware keyboard commands in the active video player.
 */
object PlayerKeyboardBridge {
    fun isActive(): Boolean = PlayerKeyboardShortcutDispatcher.isActive()

    fun handleSpace(): Boolean =
        PlayerKeyboardShortcutDispatcher.dispatch(PlayerKeyboardCommand.TogglePlayback)

    fun handleLeftArrow(): Boolean =
        PlayerKeyboardShortcutDispatcher.dispatch(PlayerKeyboardCommand.SeekBackward)

    fun handleRightArrow(): Boolean =
        PlayerKeyboardShortcutDispatcher.dispatch(PlayerKeyboardCommand.SeekForward)

    fun handleUpArrow(): Boolean =
        PlayerKeyboardShortcutDispatcher.dispatch(PlayerKeyboardCommand.VolumeUp)

    fun handleDownArrow(): Boolean =
        PlayerKeyboardShortcutDispatcher.dispatch(PlayerKeyboardCommand.VolumeDown)
}
