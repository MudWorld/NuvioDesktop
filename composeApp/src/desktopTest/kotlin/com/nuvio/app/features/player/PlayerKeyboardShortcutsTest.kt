package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerKeyboardShortcutsTest {
    @Test
    fun allowsShortcutsOnlyWhenUnlockedWithoutBlockingModalOrPip() {
        assertTrue(shouldAllowPlayerKeyboardShortcuts(controlsLocked = false, hasModalOrPanelOpen = false, isInPip = false))
        assertFalse(shouldAllowPlayerKeyboardShortcuts(controlsLocked = true, hasModalOrPanelOpen = false, isInPip = false))
        assertFalse(shouldAllowPlayerKeyboardShortcuts(controlsLocked = false, hasModalOrPanelOpen = true, isInPip = false))
        assertFalse(shouldAllowPlayerKeyboardShortcuts(controlsLocked = false, hasModalOrPanelOpen = false, isInPip = true))
    }

    @Test
    fun volumeStepperAccumulatesRapidPressesAndResyncsAfterHoldWindow() {
        val stepper = PlayerKeyboardVolumeStepper(step = 0.0625f, holdWindowMs = 700L)

        // First press reads current system volume (0.50 -> 0.5625)
        val first = stepper.nextTargetVolume(currentSystemFraction = 0.50f, deltaSteps = 1, nowEpochMs = 1_000L)
        assertEquals(0.5625f, first, 0.0001f)

        // Second rapid press 100 ms later while AVAudioSession still reports stale 0.50 -> steps from 0.5625 to 0.625
        val second = stepper.nextTargetVolume(currentSystemFraction = 0.50f, deltaSteps = 1, nowEpochMs = 1_100L)
        assertEquals(0.625f, second, 0.0001f)

        // Third rapid press down -> 0.5625
        val third = stepper.nextTargetVolume(currentSystemFraction = 0.50f, deltaSteps = -1, nowEpochMs = 1_250L)
        assertEquals(0.5625f, third, 0.0001f)

        // After hold window (> 700 ms), hardware buttons changed volume to 0.25 -> steps from 0.25 to 0.1875
        val afterWindow = stepper.nextTargetVolume(currentSystemFraction = 0.25f, deltaSteps = -1, nowEpochMs = 2_500L)
        assertEquals(0.1875f, afterWindow, 0.0001f)

        // Clamps cleanly to 0 and 1
        assertEquals(0f, stepper.nextTargetVolume(currentSystemFraction = 0.02f, deltaSteps = -1, nowEpochMs = 5_000L), 0.0001f)
        assertEquals(1f, stepper.nextTargetVolume(currentSystemFraction = 0.98f, deltaSteps = 1, nowEpochMs = 7_000L), 0.0001f)
    }

    @Test
    fun dispatcherRoutesCommandsOnlyWhenRegisteredAndAllowed() {
        val tokenA = Any()
        val tokenB = Any()
        var allowed = true
        val received = mutableListOf<PlayerKeyboardCommand>()

        try {
            assertFalse(PlayerKeyboardShortcutDispatcher.isActive())
            assertFalse(PlayerKeyboardShortcutDispatcher.dispatch(PlayerKeyboardCommand.TogglePlayback))

            PlayerKeyboardShortcutDispatcher.register(
                token = tokenA,
                isAllowed = { allowed },
                onCommand = { cmd ->
                    received += cmd
                    true
                },
            )
            assertTrue(PlayerKeyboardShortcutDispatcher.isActive())
            assertTrue(PlayerKeyboardShortcutDispatcher.dispatch(PlayerKeyboardCommand.TogglePlayback))
            assertTrue(PlayerKeyboardShortcutDispatcher.dispatch(PlayerKeyboardCommand.SeekBackward))
            assertTrue(PlayerKeyboardShortcutDispatcher.dispatch(PlayerKeyboardCommand.SeekForward))
            assertTrue(PlayerKeyboardShortcutDispatcher.dispatch(PlayerKeyboardCommand.VolumeUp))
            assertTrue(PlayerKeyboardShortcutDispatcher.dispatch(PlayerKeyboardCommand.VolumeDown))
            assertEquals(
                listOf(
                    PlayerKeyboardCommand.TogglePlayback,
                    PlayerKeyboardCommand.SeekBackward,
                    PlayerKeyboardCommand.SeekForward,
                    PlayerKeyboardCommand.VolumeUp,
                    PlayerKeyboardCommand.VolumeDown,
                ),
                received,
            )

            // When modal/chat opens -> blocked cleanly
            allowed = false
            assertFalse(PlayerKeyboardShortcutDispatcher.isActive())
            assertFalse(PlayerKeyboardShortcutDispatcher.dispatch(PlayerKeyboardCommand.TogglePlayback))
            assertEquals(5, received.size)

            // Unregistering another token must not clear active registration
            allowed = true
            PlayerKeyboardShortcutDispatcher.unregister(tokenB)
            assertTrue(PlayerKeyboardShortcutDispatcher.isActive())

            // Unregistering active token cleans up
            PlayerKeyboardShortcutDispatcher.unregister(tokenA)
            assertFalse(PlayerKeyboardShortcutDispatcher.isActive())
        } finally {
            PlayerKeyboardShortcutDispatcher.unregister(tokenA)
            PlayerKeyboardShortcutDispatcher.unregister(tokenB)
        }
    }
}
