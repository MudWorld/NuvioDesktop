package com.nuvio.app.features.profiles

internal actual object CustomAvatarPicker {
    actual val isSupported: Boolean = false
    actual suspend fun pickAndEncodeJpeg(dialogTitle: String): PickedAvatarResult = PickedAvatarResult.Unsupported
}
