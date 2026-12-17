package com.nuvio.app.features.profiles

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Color
import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

internal const val AVATAR_IMAGE_SIZE = 512
internal const val MAX_AVATAR_BYTES = 512 * 1024
private val SUPPORTED_EXTENSIONS = setOf("png", "jpg", "jpeg")

internal actual object CustomAvatarPicker {
    actual val isSupported: Boolean = true

    actual suspend fun pickAndEncodeJpeg(dialogTitle: String): PickedAvatarResult = withContext(Dispatchers.IO) {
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
        if (file.extension.lowercase() !in SUPPORTED_EXTENSIONS || !file.isFile) {
            return@withContext PickedAvatarResult.InvalidImage
        }
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@withContext PickedAvatarResult.InvalidImage
        val encoded = cropAndEncodeAvatarJpeg(bytes) ?: return@withContext PickedAvatarResult.InvalidImage
        PickedAvatarResult.Ready(encoded)
    }
}

internal fun cropAndEncodeAvatarJpeg(imageBytes: ByteArray): ByteArray? {
    if (imageBytes.isEmpty()) return null
    val decoded = runCatching {
        ImageIO.read(ByteArrayInputStream(imageBytes))
    }.getOrNull() ?: return null
    return cropAndEncodeAvatarJpeg(decoded)
}

internal fun cropAndEncodeAvatarJpeg(source: BufferedImage): ByteArray? {
    if (source.width <= 0 || source.height <= 0) return null
    val side = minOf(source.width, source.height)
    val srcX = (source.width - side) / 2
    val srcY = (source.height - side) / 2

    val cropped = BufferedImage(AVATAR_IMAGE_SIZE, AVATAR_IMAGE_SIZE, BufferedImage.TYPE_INT_RGB)
    val g = cropped.createGraphics()
    try {
        g.color = Color(0x14, 0x14, 0x14)
        g.fillRect(0, 0, AVATAR_IMAGE_SIZE, AVATAR_IMAGE_SIZE)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.drawImage(
            source,
            0,
            0,
            AVATAR_IMAGE_SIZE,
            AVATAR_IMAGE_SIZE,
            srcX,
            srcY,
            srcX + side,
            srcY + side,
            null,
        )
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
