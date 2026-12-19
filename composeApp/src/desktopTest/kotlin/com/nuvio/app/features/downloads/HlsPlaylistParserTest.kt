package com.nuvio.app.features.downloads

import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HlsPlaylistParserTest {
    @Test
    fun detectsHlsUrls() {
        assertTrue(HlsPlaylistParser.isHlsUrl("https://cdn.example.com/hls2/master.m3u8?t=abc"))
        assertTrue(HlsPlaylistParser.isHlsUrl("https://cdn.example.com/stream/master.txt"))
        assertFalse(HlsPlaylistParser.isHlsUrl("https://cdn.example.com/video/movie.mp4?d=1"))
        assertFalse(HlsPlaylistParser.isHlsUrl("magnet:?xt=urn:btih:1234"))
    }

    @Test
    fun parsesMasterPlaylistHighestBandwidthFirst() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3500000,RESOLUTION=1920x1080
            /high/index.m3u8?token=xyz
        """.trimIndent()

        assertTrue(HlsPlaylistParser.isMasterPlaylist(master))
        val variants = HlsPlaylistParser.parseMasterPlaylist(master, "https://cdn.test/v/1/master.m3u8")
        assertEquals(2, variants.size)
        assertEquals("https://cdn.test/high/index.m3u8?token=xyz", variants[0].url)
        assertEquals(3500000L, variants[0].bandwidth)
        assertEquals("https://cdn.test/v/1/low/index.m3u8", variants[1].url)
    }

    @Test
    fun parsesMediaPlaylistWithKeyMapAndByteRange() {
        val media = """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:42
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="720@0"
            #EXT-X-KEY:METHOD=AES-128,URI="../keys/enc.key"
            #EXTINF:6.0,
            seg_0.ts
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:1000@500
            seg_1.ts
        """.trimIndent()

        val parsed = HlsPlaylistParser.parseMediaPlaylist(media, "https://cdn.test/hls/v1/index.m3u8?a=1")
        assertEquals("https://cdn.test/hls/v1/init.mp4", parsed.initSegmentUrl)
        assertEquals(720L, parsed.initSegmentByteRange?.length)
        assertEquals(0L, parsed.initSegmentByteRange?.offset)
        assertEquals(2, parsed.segments.size)

        val seg0 = parsed.segments[0]
        assertEquals("https://cdn.test/hls/v1/seg_0.ts", seg0.url)
        assertEquals(42L, seg0.mediaSequence)
        assertEquals("https://cdn.test/hls/keys/enc.key", seg0.key?.uri)

        val seg1 = parsed.segments[1]
        assertEquals(43L, seg1.mediaSequence)
        assertEquals(1000L, seg1.byteRange?.length)
        assertEquals(500L, seg1.byteRange?.offset)

        val iv = HlsPlaylistParser.deriveAesIv(assertNotNull(seg1.key), seg1.mediaSequence)
        assertEquals(43.toByte(), iv[15])
        assertEquals(0.toByte(), iv[0])
    }

    @Test
    fun decryptsAes128CbcMatchesJvmCipher() {
        val key = ByteArray(16) { (it + 1).toByte() }
        val iv = ByteArray(16) { (16 - it).toByte() }
        val plain = "WatchParty HLS AES-128-CBC test payload across multiple blocks!".encodeToByteArray()

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val encrypted = cipher.doFinal(plain)

        val decrypted = Aes128Cbc.decrypt(encrypted, key, iv)
        assertContentEquals(plain, decrypted)
    }

    @Test
    fun findsSoundThatComesAsItsOwnStream() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="en",DEFAULT=NO,URI="en/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="de",DEFAULT=YES,URI="de/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="inside",NAME="de",DEFAULT=YES
            #EXT-X-STREAM-INF:BANDWIDTH=3000,CODECS="avc1.64001f,mp4a.40.2",AUDIO="a"
            high.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000,AUDIO="inside"
            middle.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1000
            low.m3u8
        """.trimIndent()
        val variants = HlsPlaylistParser.parseMasterPlaylist(master, "https://cdn.example.com/v/master.m3u8")
        assertEquals(listOf("https://cdn.example.com/v/de/index.m3u8", null, null), variants.map { it.audioUrl })
    }
}
