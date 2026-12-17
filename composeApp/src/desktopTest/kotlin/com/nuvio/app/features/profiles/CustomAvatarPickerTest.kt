package com.nuvio.app.features.profiles

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CustomAvatarPickerTest {
    @Test
    fun cropsLandscapePngWithAlphaTo512JpegWithinLimit() {
        val image = BufferedImage(1200, 800, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            // Outer bars red, center 800x800 square bright blue
            g.color = Color.RED
            g.fillRect(0, 0, 1200, 800)
            g.color = Color(20, 120, 240, 220)
            g.fillRect(200, 0, 800, 800)
        } finally {
            g.dispose()
        }
        val pngBytes = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()

        val jpegBytes = cropAndEncodeAvatarJpeg(pngBytes)
        assertNotNull(jpegBytes)
        assertJpegValid512(jpegBytes)

        val decoded = ImageIO.read(ByteArrayInputStream(jpegBytes))
        assertNotNull(decoded)
        // Left edge of the 512x512 square should be blue (center crop excluded the red side bars)
        val edgePixel = Color(decoded.getRGB(8, 256))
        assertTrue(edgePixel.blue > edgePixel.red, "Expected center crop to exclude red side bars, got $edgePixel")
    }

    @Test
    fun scalesPortraitImageTo512Jpeg() {
        val image = BufferedImage(400, 900, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.color = Color(30, 180, 90)
            g.fillRect(0, 0, 400, 900)
        } finally {
            g.dispose()
        }

        val jpegBytes = cropAndEncodeAvatarJpeg(image)
        assertNotNull(jpegBytes)
        assertJpegValid512(jpegBytes)
    }

    @Test
    fun keepsNoisyHighDetailImageWithin512KbLimit() {
        val rng = Random(42)
        val image = BufferedImage(1024, 1024, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 1024) {
            for (x in 0 until 1024) {
                image.setRGB(x, y, rng.nextInt(0x1000000))
            }
        }

        val jpegBytes = cropAndEncodeAvatarJpeg(image)
        assertNotNull(jpegBytes)
        assertJpegValid512(jpegBytes)
    }

    @Test
    fun rejectsEmptyOrInvalidImageBytes() {
        assertNull(cropAndEncodeAvatarJpeg(byteArrayOf()))
        assertNull(cropAndEncodeAvatarJpeg("not an image".encodeToByteArray()))
    }

    private fun assertJpegValid512(bytes: ByteArray) {
        assertTrue(bytes.size in 4..MAX_AVATAR_BYTES, "Unexpected JPEG size: ${bytes.size}")
        assertEquals(0xFF.toByte(), bytes[0])
        assertEquals(0xD8.toByte(), bytes[1])
        assertEquals(0xFF.toByte(), bytes[2])
        val decoded = ImageIO.read(ByteArrayInputStream(bytes))
        assertNotNull(decoded)
        assertEquals(AVATAR_IMAGE_SIZE, decoded.width)
        assertEquals(AVATAR_IMAGE_SIZE, decoded.height)
    }
}
