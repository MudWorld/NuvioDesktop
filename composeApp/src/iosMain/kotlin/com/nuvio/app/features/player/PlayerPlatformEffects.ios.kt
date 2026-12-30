package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nuvio.app.features.watchprogress.WatchProgressClock
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.outputVolume
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNotificationCenter
import platform.MediaPlayer.MPVolumeView
import platform.UIKit.UIApplication
import platform.UIKit.UIControlEventValueChanged
import platform.UIKit.UIScreen
import platform.UIKit.UISlider
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene

private const val lockPlayerToLandscapeNotification = "NuvioPlayerLockLandscape"
private const val unlockPlayerOrientationNotification = "NuvioPlayerUnlockOrientation"
private var playerLandscapeLockCount = 0

@Composable
actual fun LockPlayerToLandscape() {
    DisposableEffect(Unit) {
        playerLandscapeLockCount += 1
        if (playerLandscapeLockCount == 1) {
            NSNotificationCenter.defaultCenter.postNotificationName(
                lockPlayerToLandscapeNotification,
                null,
            )
        }

        onDispose {
            playerLandscapeLockCount -= 1
            if (playerLandscapeLockCount == 0) {
                NSNotificationCenter.defaultCenter.postNotificationName(
                    unlockPlayerOrientationNotification,
                    null,
                )
            }
        }
    }
}

@Composable
actual fun FullscreenPlayerDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            usePlatformInsets = false,
            useSoftwareKeyboardInset = false,
        ),
        content = content,
    )
}

@Composable
actual fun HidePlayerSystemBars() = Unit

@Composable
actual fun EnterImmersivePlayerMode(keepScreenAwake: Boolean) {
    SideEffect {
        UIApplication.sharedApplication.setIdleTimerDisabled(keepScreenAwake)
    }

    DisposableEffect(Unit) {
        onDispose {
            UIApplication.sharedApplication.setIdleTimerDisabled(false)
        }
    }
}

@Composable
actual fun ManagePlayerPictureInPicture(
    isPlaying: Boolean,
    videoSize: IntSize,
) = Unit

actual fun togglePlayerPictureInPicture() = Unit

@Composable
actual fun rememberIsInPictureInPicture(): Boolean = false

@Composable
internal actual fun rememberPlatformPlayerGestureController(): PlayerGestureController? {
    val controller = remember { IOSPlayerGestureController() }

    DisposableEffect(controller) {
        controller.attach()
        onDispose {
            controller.dispose()
        }
    }

    return controller
}

@OptIn(ExperimentalForeignApi::class)
private class IOSPlayerGestureController : PlayerGestureController {
    private val volumeView = MPVolumeView().apply {
        setFrame(CGRectMake(-2000.0, -2000.0, 1.0, 1.0))
        hidden = false
        alpha = 0.0001
        userInteractionEnabled = false
    }
    private var cachedVolumeSlider: UISlider? = null
    private val brightnessThrottler = PlayerHardwareLevelThrottler(minDelta = 0.015f, minIntervalMs = 32L)
    private val volumeThrottler = PlayerHardwareLevelThrottler(minDelta = 0.02f, minIntervalMs = 45L)
    private val originalBrightness = UIScreen.mainScreen.brightness
    private var didAdjustBrightness = false
    private var brightnessRestored = false

    fun attach() {
        ensureVolumeViewAttached()
        resolveVolumeSlider()
    }

    override fun currentBrightness(): Float {
        val current = UIScreen.mainScreen.brightness.toFloat().coerceIn(0f, 1f)
        brightnessThrottler.reset(current)
        return current
    }

    override fun setBrightness(level: Float): Float {
        val target = level.coerceIn(0f, 1f)
        didAdjustBrightness = true
        val now = WatchProgressClock.nowEpochMs()
        brightnessThrottler.onUpdate(target = target, nowEpochMs = now)?.let { toCommit ->
            UIScreen.mainScreen.brightness = toCommit.toDouble()
        }
        return target
    }

    override fun currentVolume(): PlayerAudioLevel {
        val current = AVAudioSession.sharedInstance().outputVolume.coerceIn(0f, 1f)
        volumeThrottler.reset(current)
        return PlayerAudioLevel(
            fraction = current,
            isMuted = current <= 0.001f,
        )
    }

    override fun setVolume(level: Float): PlayerAudioLevel {
        return applyVolume(level = level, force = false)
    }

    override fun setVolumeImmediate(level: Float): PlayerAudioLevel {
        return applyVolume(level = level, force = true)
    }

    override fun commitPendingAdjustments() {
        val now = WatchProgressClock.nowEpochMs()
        brightnessThrottler.flush(now)?.let { toCommit ->
            didAdjustBrightness = true
            UIScreen.mainScreen.brightness = toCommit.toDouble()
        }
        volumeThrottler.flush(now)?.let { toCommit ->
            writeVolumeSlider(toCommit)
        }
    }

    fun dispose() {
        val now = WatchProgressClock.nowEpochMs()
        volumeThrottler.flush(now)?.let(::writeVolumeSlider)
        volumeView.removeFromSuperview()
        restoreBrightness()
    }

    private fun applyVolume(level: Float, force: Boolean): PlayerAudioLevel {
        val target = level.coerceIn(0f, 1f)
        val now = WatchProgressClock.nowEpochMs()
        volumeThrottler.onUpdate(target = target, nowEpochMs = now, force = force)?.let { toCommit ->
            writeVolumeSlider(toCommit)
        }
        return PlayerAudioLevel(
            fraction = target,
            isMuted = target <= 0.001f,
        )
    }

    private fun writeVolumeSlider(value: Float) {
        ensureVolumeViewAttached()
        val slider = resolveVolumeSlider() ?: return
        slider.value = value
        slider.sendActionsForControlEvents(UIControlEventValueChanged)
    }

    private fun ensureVolumeViewAttached() {
        if (volumeView.superview != null) return
        val window = activeKeyWindow() ?: return
        window.addSubview(volumeView)
    }

    private fun resolveVolumeSlider(): UISlider? {
        cachedVolumeSlider?.let { return it }
        val found = volumeView.subviews.filterIsInstance<UISlider>().firstOrNull()
        cachedVolumeSlider = found
        return found
    }

    private fun activeKeyWindow(): UIWindow? {
        val scenes = UIApplication.sharedApplication.connectedScenes
        for (scene in scenes) {
            val windowScene = scene as? UIWindowScene ?: continue
            windowScene.keyWindow?.let { return it }
            windowScene.windows.filterIsInstance<UIWindow>().firstOrNull()?.let { return it }
        }
        return null
    }

    private fun restoreBrightness() {
        if (brightnessRestored || !didAdjustBrightness) return
        brightnessRestored = true
        UIScreen.mainScreen.brightness = originalBrightness
    }
}
