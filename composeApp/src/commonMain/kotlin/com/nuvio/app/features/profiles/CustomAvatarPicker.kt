package com.nuvio.app.features.profiles

import androidx.compose.ui.graphics.ImageBitmap

/** A picture from the computer, already turned upright, ready for the crop window. */
internal class PickedAvatarImage(
    val preview: ImageBitmap,
    val width: Int,
    val height: Int,
    internal val source: Any,
)

internal sealed interface PickedAvatarResult {
    data object Cancelled : PickedAvatarResult
    data object Unsupported : PickedAvatarResult
    data object InvalidImage : PickedAvatarResult
    data class Picked(val image: PickedAvatarImage) : PickedAvatarResult
}

internal expect object CustomAvatarPicker {
    val isSupported: Boolean

    /** Lets the user choose a PNG or JPEG file. */
    suspend fun pickImage(dialogTitle: String): PickedAvatarResult

    /** The chosen square as a 512x512 JPEG of at most 512 KB, or null when that fails. */
    suspend fun encode(image: PickedAvatarImage, crop: AvatarCropRect): ByteArray?
}
