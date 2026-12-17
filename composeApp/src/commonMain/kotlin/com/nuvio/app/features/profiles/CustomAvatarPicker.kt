package com.nuvio.app.features.profiles

internal sealed interface PickedAvatarResult {
    data object Cancelled : PickedAvatarResult
    data object Unsupported : PickedAvatarResult
    data object InvalidImage : PickedAvatarResult
    data class Ready(val jpegBytes: ByteArray) : PickedAvatarResult
}

internal expect object CustomAvatarPicker {
    val isSupported: Boolean
    suspend fun pickAndEncodeJpeg(dialogTitle: String): PickedAvatarResult
}
