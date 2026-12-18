package com.nuvio.app.features.profiles

import kotlin.math.min
import kotlin.math.roundToInt

/** How far the crop window can zoom in: 4 means a quarter of the shorter side. */
internal const val AVATAR_MAX_ZOOM = 4f

/** The square part of a picture that becomes the profile picture, in picture pixels. */
internal data class AvatarCropRect(val left: Int, val top: Int, val side: Int)

/** What the user set in the crop window: zoom 1 shows the largest square, the centre says where it sits. */
internal data class AvatarCrop(val zoom: Float, val centerX: Float, val centerY: Float)

private fun cropSide(width: Int, height: Int, zoom: Float): Float =
    (min(width, height) / zoom.coerceIn(1f, AVATAR_MAX_ZOOM)).coerceAtLeast(1f)

/** Keeps the square inside the picture. */
internal fun AvatarCrop.clamped(width: Int, height: Int): AvatarCrop {
    val z = zoom.coerceIn(1f, AVATAR_MAX_ZOOM)
    val half = cropSide(width, height, z) / 2f
    return AvatarCrop(
        zoom = z,
        centerX = centerX.coerceIn(half, width - half),
        centerY = centerY.coerceIn(half, height - half),
    )
}

/** Start: the middle of wide pictures; on tall ones a bit higher, where faces usually are. */
internal fun initialAvatarCrop(width: Int, height: Int): AvatarCrop {
    val y = if (height > width * 1.2f) height / 3f else height / 2f
    return AvatarCrop(1f, width / 2f, y).clamped(width, height)
}

internal fun AvatarCrop.rect(width: Int, height: Int): AvatarCropRect {
    val c = clamped(width, height)
    val side = cropSide(width, height, c.zoom).roundToInt().coerceIn(1, min(width, height))
    val left = (c.centerX - side / 2f).roundToInt().coerceIn(0, width - side)
    val top = (c.centerY - side / 2f).roundToInt().coerceIn(0, height - side)
    return AvatarCropRect(left, top, side)
}

/** Dragging the picture by (dx, dy) screen pixels in a window [viewPx] wide moves the square the other way. */
internal fun AvatarCrop.panBy(width: Int, height: Int, dx: Float, dy: Float, viewPx: Float): AvatarCrop {
    if (viewPx <= 0f) return this
    val scale = cropSide(width, height, zoom) / viewPx
    return copy(centerX = centerX - dx * scale, centerY = centerY - dy * scale).clamped(width, height)
}

internal fun AvatarCrop.withZoom(width: Int, height: Int, newZoom: Float): AvatarCrop =
    copy(zoom = newZoom).clamped(width, height)

/** True for a picture this app uploaded to our own server (shown as "own picture", not as a link). */
internal fun isOwnUploadedAvatar(url: String): Boolean =
    url.contains("/storage/v1/object/public/avatars/custom-")

/**
 * The EXIF orientation (1..8) of a JPEG, 1 when there is none. Phones store photos sideways and only
 * note how to turn them; without this a portrait photo would come out lying on its side.
 */
internal fun jpegExifOrientation(bytes: ByteArray): Int {
    fun u8(i: Int) = bytes[i].toInt() and 0xFF
    fun u16be(i: Int) = (u8(i) shl 8) or u8(i + 1)
    if (bytes.size < 4 || u8(0) != 0xFF || u8(1) != 0xD8) return 1
    var i = 2
    while (i + 4 <= bytes.size) {
        if (u8(i) != 0xFF) return 1
        val marker = u8(i + 1)
        if (marker == 0xFF) {
            i += 1
            continue
        }
        if (marker == 0xD9 || marker == 0xDA) return 1
        val length = u16be(i + 2)
        if (length < 2) return 1
        val end = minOf(bytes.size, i + 2 + length)
        val start = i + 4
        if (marker == 0xE1 && end - start >= 14 &&
            bytes.copyOfRange(start, start + 6).contentEquals(byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0))
        ) {
            return tiffOrientation(bytes, start + 6, end)
        }
        i += 2 + length
    }
    return 1
}

private fun tiffOrientation(bytes: ByteArray, tiff: Int, end: Int): Int {
    fun u8(i: Int) = bytes[i].toInt() and 0xFF
    val little = when {
        u8(tiff) == 0x49 && u8(tiff + 1) == 0x49 -> true
        u8(tiff) == 0x4D && u8(tiff + 1) == 0x4D -> false
        else -> return 1
    }
    fun u16(i: Int): Int = if (i + 2 > end) -1 else if (little) u8(i) or (u8(i + 1) shl 8) else (u8(i) shl 8) or u8(i + 1)
    fun u32(i: Int): Long = if (i + 4 > end) -1 else if (little) {
        (u8(i).toLong()) or (u8(i + 1).toLong() shl 8) or (u8(i + 2).toLong() shl 16) or (u8(i + 3).toLong() shl 24)
    } else {
        (u8(i).toLong() shl 24) or (u8(i + 1).toLong() shl 16) or (u8(i + 2).toLong() shl 8) or u8(i + 3).toLong()
    }
    if (u16(tiff + 2) != 42) return 1
    val ifd = u32(tiff + 4)
    if (ifd < 8 || tiff + ifd + 2 > end) return 1
    val first = tiff + ifd.toInt()
    val count = u16(first)
    if (count <= 0) return 1
    for (n in 0 until count) {
        val entry = first + 2 + n * 12
        if (entry + 12 > end) return 1
        if (u16(entry) == 0x0112) {
            val value = u16(entry + 8)
            return if (value in 1..8) value else 1
        }
    }
    return 1
}
