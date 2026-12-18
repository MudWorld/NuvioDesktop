package com.nuvio.app.features.profiles

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AvatarCropTest {
    @Test
    fun startsWithTheLargestSquare() {
        assertEquals(AvatarCropRect(200, 0, 800), initialAvatarCrop(1200, 800).rect(1200, 800))
        // Tall pictures start higher up, where faces usually are, but stay inside.
        val tall = initialAvatarCrop(400, 1200).rect(400, 1200)
        assertEquals(400, tall.side)
        assertEquals(200, tall.top)
    }

    @Test
    fun zoomMakesTheSquareSmallerAndStaysInside() {
        val crop = initialAvatarCrop(1000, 1000).withZoom(1000, 1000, 4f)
        assertEquals(AvatarCropRect(375, 375, 250), crop.rect(1000, 1000))
        assertEquals(1f, initialAvatarCrop(1000, 1000).withZoom(1000, 1000, 0.2f).zoom)
        assertEquals(AVATAR_MAX_ZOOM, initialAvatarCrop(1000, 1000).withZoom(1000, 1000, 99f).zoom)
    }

    @Test
    fun draggingMovesThePictureNotTheWindow() {
        val start = initialAvatarCrop(1000, 1000).withZoom(1000, 1000, 2f)   // square of 500 in a 250 px window
        val moved = start.panBy(1000, 1000, dx = 50f, dy = 0f, viewPx = 250f)
        // Dragging right by 50 screen px shows more of the left: 50 * 500 / 250 = 100 picture px.
        assertEquals(start.centerX - 100f, moved.centerX)
        // Far drags stop at the edge.
        val edge = start.panBy(1000, 1000, dx = 10_000f, dy = -10_000f, viewPx = 250f).rect(1000, 1000)
        assertEquals(0, edge.left)
        assertEquals(500, edge.top)
    }

    @Test
    fun knowsOwnUploads() {
        assertTrue(isOwnUploadedAvatar("https://sync.mudworld.space/storage/v1/object/public/avatars/custom-0a1b.jpg"))
        assertFalse(isOwnUploadedAvatar("https://sync.mudworld.space/storage/v1/object/public/avatars/avatar_goku_1.png"))
        assertFalse(isOwnUploadedAvatar("https://example.com/me.jpg"))
    }

    @Test
    fun readsTheServerAnswer() {
        val url = "https://sync.mudworld.space/storage/v1/object/public/avatars/custom-ab.jpg"
        assertEquals(url, parseAvatarUploadUrl("""{"ok":true,"avatar_url":"$url"}"""))
        assertEquals(url, parseAvatarUploadUrl("""[{"ok":true,"avatar_url":"$url"}]"""))
        assertNull(parseAvatarUploadUrl("""{"ok":true,"avatar_url":"http://insecure/x.jpg"}"""))
        assertNull(parseAvatarUploadUrl("not json"))
    }

    @Test
    fun readsTheExifOrientation() {
        assertEquals(6, jpegExifOrientation(jpegWithOrientation(sampleJpeg(), 6, bigEndian = true)))
        assertEquals(8, jpegExifOrientation(jpegWithOrientation(sampleJpeg(), 8, bigEndian = false)))
        assertEquals(1, jpegExifOrientation(sampleJpeg()))
        assertEquals(1, jpegExifOrientation(byteArrayOf(1, 2, 3)))
        assertEquals(1, jpegExifOrientation(jpegWithOrientation(sampleJpeg(), 6, bigEndian = true).copyOf(30)))
    }

    @Test
    fun turnsSidewaysPhonePhotosUpright() {
        // Stored lying down: 300 wide, 100 high, red on the left. Orientation 6 = turn right a quarter.
        val bytes = jpegWithOrientation(sampleJpeg(300, 100), 6, bigEndian = true)
        val upright = loadAvatarSource(bytes)
        assertNotNull(upright)
        assertEquals(100, upright.width)
        assertEquals(300, upright.height)
        // The red left part is now at the top.
        val top = Color(upright.getRGB(50, 20))
        val bottom = Color(upright.getRGB(50, 280))
        assertTrue(top.red > 150 && top.blue < 100, "top should be red, was $top")
        assertTrue(bottom.blue > 150 && bottom.red < 100, "bottom should be blue, was $bottom")
    }

    @Test
    fun encodesTheChosenPart() {
        // Left half red, right half blue; choosing the right square gives a blue picture.
        val image = BufferedImage(800, 400, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = Color.RED
        g.fillRect(0, 0, 400, 400)
        g.color = Color.BLUE
        g.fillRect(400, 0, 400, 400)
        g.dispose()
        val jpeg = encodeAvatarCrop(image, AvatarCropRect(400, 0, 400))
        assertNotNull(jpeg)
        val decoded = ImageIO.read(ByteArrayInputStream(jpeg))
        assertEquals(AVATAR_IMAGE_SIZE, decoded.width)
        val pixel = Color(decoded.getRGB(256, 256))
        assertTrue(pixel.blue > 200 && pixel.red < 60, "expected blue, got $pixel")
    }

    @Test
    fun shrinksHugePictures() {
        val image = BufferedImage(5000, 2500, BufferedImage.TYPE_INT_RGB)
        val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        val loaded = loadAvatarSource(bytes)
        assertNotNull(loaded)
        assertEquals(AVATAR_WORK_SIDE, loaded.width)
        assertEquals(1024, loaded.height)
    }

    private fun sampleJpeg(width: Int = 32, height: Int = 32): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = Color.RED
        g.fillRect(0, 0, width / 2, height)
        g.color = Color.BLUE
        g.fillRect(width / 2, 0, width - width / 2, height)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(image, "jpeg", it) }.toByteArray()
    }

    /** Puts an EXIF block with only the orientation right after the start of the JPEG. */
    private fun jpegWithOrientation(jpeg: ByteArray, orientation: Int, bigEndian: Boolean): ByteArray {
        fun u16(v: Int) = if (bigEndian) byteArrayOf((v shr 8).toByte(), v.toByte()) else byteArrayOf(v.toByte(), (v shr 8).toByte())
        fun u32(v: Int) = if (bigEndian) {
            byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        } else {
            byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        }
        val tiff = (if (bigEndian) "MM".encodeToByteArray() else "II".encodeToByteArray()) +
            u16(42) + u32(8) + u16(1) +
            u16(0x0112) + u16(3) + u32(1) + u16(orientation) + u16(0) +
            u32(0)
        val payload = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0) + tiff
        val length = payload.size + 2
        val segment = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), length.toByte()) + payload
        // After the JFIF block when there is one, as cameras do.
        val at = if (jpeg[3] == 0xE0.toByte()) 4 + (((jpeg[4].toInt() and 0xFF) shl 8) or (jpeg[5].toInt() and 0xFF)) else 2
        return jpeg.copyOfRange(0, at) + segment + jpeg.copyOfRange(at, jpeg.size)
    }
}
