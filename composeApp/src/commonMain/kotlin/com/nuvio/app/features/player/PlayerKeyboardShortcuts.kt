package com.nuvio.app.features.player

internal const val PLAYER_KEYBOARD_SEEK_STEP_MS = 10_000L
internal const val PLAYER_KEYBOARD_VOLUME_STEP = 0.0625f // 1/16, matching iPad hardware volume buttons
internal const val PLAYER_KEYBOARD_VOLUME_HOLD_WINDOW_MS = 700L

internal enum class PlayerKeyboardCommand {
    TogglePlayback,
    SeekBackward,
    SeekForward,
    VolumeUp,
    VolumeDown,
}

internal fun shouldAllowPlayerKeyboardShortcuts(
    controlsLocked: Boolean,
    hasModalOrPanelOpen: Boolean,
    isInPip: Boolean,
): Boolean = !controlsLocked && !hasModalOrPanelOpen && !isInPip

/**
 * Tracks rapid keyboard volume presses / key-repeat so up/down arrow keys adjust volume smoothly
 * even when iOS `AVAudioSession.outputVolume` lags behind by ~50-150 ms after setting the slider.
 */
internal class PlayerKeyboardVolumeStepper(
    private val step: Float = PLAYER_KEYBOARD_VOLUME_STEP,
    private val holdWindowMs: Long = PLAYER_KEYBOARD_VOLUME_HOLD_WINDOW_MS,
) {
    private var lastTargetFraction: Float? = null
    private var lastUpdateEpochMs: Long = Long.MIN_VALUE

    fun nextTargetVolume(
        currentSystemFraction: Float,
        deltaSteps: Int,
        nowEpochMs: Long,
    ): Float {
        val elapsed = if (lastUpdateEpochMs == Long.MIN_VALUE) Long.MAX_VALUE else nowEpochMs - lastUpdateEpochMs
        val base = if (lastTargetFraction != null && elapsed in 0L..holdWindowMs) {
            lastTargetFraction!!
        } else {
            currentSystemFraction.coerceIn(0f, 1f)
        }
        val raw = (base + deltaSteps * step).coerceIn(0f, 1f)
        val snapped = when {
            raw < 0.005f -> 0f
            raw > 0.995f -> 1f
            else -> raw
        }
        lastTargetFraction = snapped
        lastUpdateEpochMs = nowEpochMs
        return snapped
    }

    fun reset() {
        lastTargetFraction = null
        lastUpdateEpochMs = Long.MIN_VALUE
    }
}

/**
 * Connects platform hardware-keyboard callbacks (such as iPad Magic Keyboard UIKeyCommands)
 * to the currently visible [PlayerScreenRuntime].
 */
internal object PlayerKeyboardShortcutDispatcher {
    private class Registration(
        val token: Any,
        val isAllowed: () -> Boolean,
        val onCommand: (PlayerKeyboardCommand) -> Boolean,
    )

    private var active: Registration? = null

    fun register(
        token: Any,
        isAllowed: () -> Boolean,
        onCommand: (PlayerKeyboardCommand) -> Boolean,
    ) {
        active = Registration(token = token, isAllowed = isAllowed, onCommand = onCommand)
    }

    fun unregister(token: Any) {
        if (active?.token === token) {
            active = null
        }
    }

    fun isActive(): Boolean {
        val current = active ?: return false
        return runCatching { current.isAllowed() }.getOrDefault(false)
    }

    fun dispatch(command: PlayerKeyboardCommand): Boolean {
        val current = active ?: return false
        if (!runCatching { current.isAllowed() }.getOrDefault(false)) return false
        return runCatching { current.onCommand(command) }.getOrDefault(false)
    }
}
