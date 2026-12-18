package com.nuvio.app.features.profiles

internal actual object CustomAvatarPicker {
    actual val isSupported: Boolean = false
    actual suspend fun pickImage(dialogTitle: String): PickedAvatarResult = PickedAvatarResult.Unsupported
    actual suspend fun encode(image: PickedAvatarImage, crop: AvatarCropRect): ByteArray? = null
}
