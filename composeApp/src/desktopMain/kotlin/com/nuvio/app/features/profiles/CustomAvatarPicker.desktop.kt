package com.nuvio.app.features.profiles

import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Color
import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

internal const val AVATAR_IMAGE_SIZE = 512
internal const val MAX_AVATAR_BYTES = 512 * 1024
/** Big photos are shrunk to this first; the crop window and a 512 px picture need no more. */
internal const val AVATAR_WORK_SIDE = 2048
/** Files above this are not read at all. */
private const val MAX_FILE_BYTES = 40L * 1024 * 1024
private val SUPPORTED_EXTENSIONS = setOf("png", "jpg", "jpeg")

internal actual object CustomAvatarPicker {
    actual val isSupported: Boolean = true

    actual suspend fun pickImage(dialogTitle: String): PickedAvatarResult = withContext(Dispatchers.IO) {
        var selectedFile: File? = null
        val showPicker = Runnable {
            val owner = Frame.getFrames().firstOrNull { it.isVisible }
            val dialog = FileDialog(owner, dialogTitle, FileDialog.LOAD)
            dialog.file = "*.png;*.jpg;*.jpeg"
            dialog.setFilenameFilter { _, name ->
                name.substringAfterLast('.', "").lowercase() in SUPPORTED_EXTENSIONS
            }
            dialog.isVisible = true
            val dir = dialog.directory
            val file = dialog.file
            if (dir != null && file != null) {
                selectedFile = File(dir, file)
            }
        }
        if (EventQueue.isDispatchThread()) {
            showPicker.run()
        } else {
            EventQueue.invokeAndWait(showPicker)
        }
        val file = selectedFile ?: return@withContext PickedAvatarResult.Cancelled
        if (file.extension.lowercase() !in SUPPORTED_EXTENSIONS || !file.isFile || file.length() > MAX_FILE_BYTES) {
            return@withContext PickedAvatarResult.InvalidImage
        }
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@withContext PickedAvatarResult.InvalidImage
        val image = loadAvatarSource(bytes) ?: return@withContext PickedAvatarResult.InvalidImage
        val preview = runCatching { image.toComposeImageBitmap() }.getOrNull()
            ?: return@withContext PickedAvatarResult.InvalidImage
        PickedAvatarResult.Picked(PickedAvatarImage(preview, image.width, image.height, image))
    }

    actual suspend fun encode(image: PickedAvatarImage, crop: AvatarCropRect): ByteArray? =
        withContext(Dispatchers.Default) {
            (image.source as? BufferedImage)?.let { encodeAvatarCrop(it, crop) }
        }
}

/** Reads a PNG or JPEG, turns it upright as the phone noted, and shrinks it to at most [AVATAR_WORK_SIDE]. */
internal fun loadAvatarSource(imageBytes: ByteArray): BufferedImage? {
    if (imageBytes.isEmpty()) return null
    val decoded = runCatching { ImageIO.read(ByteArrayInputStream(imageBytes)) }.getOrNull() ?: return null
    if (decoded.width <= 0 || decoded.height <= 0) return null
    val upright = orientUpright(decoded, jpegExifOrientation(imageBytes))
    return shrinkTo(upright, AVATAR_WORK_SIDE)
}

/** Applies an EXIF orientation (1..8); see [jpegExifOrientation]. */
internal fun orientUpright(source: BufferedImage, orientation: Int): BufferedImage {
    if (orientation !in 2..8) return source
    val w = source.width.toDouble()
    val h = source.height.toDouble()
    val swap = orientation >= 5
    val transform = when (orientation) {
        2 -> AffineTransform(-1.0, 0.0, 0.0, 1.0, w, 0.0)          // mirrored
        3 -> AffineTransform(-1.0, 0.0, 0.0, -1.0, w, h)           // upside down
        4 -> AffineTransform(1.0, 0.0, 0.0, -1.0, 0.0, h)          // mirrored upside down
        5 -> AffineTransform(0.0, 1.0, 1.0, 0.0, 0.0, 0.0)         // mirrored, lying on the side
        6 -> AffineTransform(0.0, 1.0, -1.0, 0.0, h, 0.0)          // turn a quarter to the right
        7 -> AffineTransform(0.0, -1.0, -1.0, 0.0, h, w)           // mirrored, lying on the other side
        else -> AffineTransform(0.0, -1.0, 1.0, 0.0, 0.0, w)       // 8: turn a quarter to the left
    }
    val out = BufferedImage(
        if (swap) source.height else source.width,
        if (swap) source.width else source.height,
        BufferedImage.TYPE_INT_ARGB,
    )
    val g = out.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
        g.drawImage(source, transform, null)
    } finally {
        g.dispose()
    }
    return out
}

private fun shrinkTo(source: BufferedImage, maxSide: Int): BufferedImage {
    val longest = maxOf(source.width, source.height)
    if (longest <= maxSide) return source
    val scale = maxSide.toDouble() / longest
    val w = (source.width * scale).toInt().coerceAtLeast(1)
    val h = (source.height * scale).toInt().coerceAtLeast(1)
    val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.drawImage(source, 0, 0, w, h, null)
    } finally {
        g.dispose()
    }
    return out
}

/** Middle square of a picture file as JPEG (kept for callers without a crop window). */
internal fun cropAndEncodeAvatarJpeg(imageBytes: ByteArray): ByteArray? {
    val image = loadAvatarSource(imageBytes) ?: return null
    return cropAndEncodeAvatarJpeg(image)
}

internal fun cropAndEncodeAvatarJpeg(source: BufferedImage): ByteArray? {
    if (source.width <= 0 || source.height <= 0) return null
    return encodeAvatarCrop(source, AvatarCrop(1f, source.width / 2f, source.height / 2f).rect(source.width, source.height))
}

/** The square [crop] of [source] as a 512x512 JPEG within [MAX_AVATAR_BYTES]; see-through parts turn dark. */
internal fun encodeAvatarCrop(source: BufferedImage, crop: AvatarCropRect): ByteArray? {
    if (source.width <= 0 || source.height <= 0) return null
    val side = crop.side.coerceIn(1, minOf(source.width, source.height))
    val left = crop.left.coerceIn(0, source.width - side)
    val top = crop.top.coerceIn(0, source.height - side)

    val cropped = BufferedImage(AVATAR_IMAGE_SIZE, AVATAR_IMAGE_SIZE, BufferedImage.TYPE_INT_RGB)
    val g = cropped.createGraphics()
    try {
        g.color = Color(0x14, 0x14, 0x14)
        g.fillRect(0, 0, AVATAR_IMAGE_SIZE, AVATAR_IMAGE_SIZE)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.drawImage(source, 0, 0, AVATAR_IMAGE_SIZE, AVATAR_IMAGE_SIZE, left, top, left + side, top + side, null)
    } finally {
        g.dispose()
    }

    for (quality in floatArrayOf(0.85f, 0.75f, 0.65f, 0.55f, 0.45f, 0.35f)) {
        val encoded = encodeAvatarJpeg(cropped, quality) ?: continue
        if (encoded.size <= MAX_AVATAR_BYTES) return encoded
    }
    return null
}

private fun encodeAvatarJpeg(image: BufferedImage, quality: Float): ByteArray? {
    val writers = ImageIO.getImageWritersByFormatName("jpeg")
    if (!writers.hasNext()) return null
    val writer = writers.next()
    val out = ByteArrayOutputStream()
    try {
        ImageIO.createImageOutputStream(out).use { ios ->
            writer.output = ios
            val param = writer.defaultWriteParam
            if (param.canWriteCompressed()) {
                param.compressionMode = ImageWriteParam.MODE_EXPLICIT
                param.compressionQuality = quality.coerceIn(0.1f, 1.0f)
            }
            writer.write(null, IIOImage(image, null, null), param)
            ios.flush()
        }
        val bytes = out.toByteArray()
        return bytes.takeIf {
            it.size >= 3 && it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte() && it[2] == 0xFF.toByte()
        }
    } catch (_: Throwable) {
        return null
    } finally {
        writer.dispose()
    }
}
