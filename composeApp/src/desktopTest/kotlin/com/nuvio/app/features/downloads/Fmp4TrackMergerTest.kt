package com.nuvio.app.features.downloads

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Pure-Kotlin JVM verification of [Fmp4TrackMerger] + [HlsPlaylistParser] separate-audio track merging. */
class Fmp4TrackMergerTest {
    @Test
    fun interleavesAndMergesPictureAndSoundFmp4TracksCleanly() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio0",NAME="default",DEFAULT=YES,URI="audio.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1811881,AUDIO="audio0"
            video.m3u8
        """.trimIndent()
        val variants = HlsPlaylistParser.parseMasterPlaylist(master, "https://cdn.test/hls/master.m3u8")
        assertEquals("https://cdn.test/hls/video.m3u8", variants.first().url)
        assertEquals("https://cdn.test/hls/audio.m3u8", variants.first().audioUrl)

        val videoInit = init("vide")
        val audioInit = init("soun")
        val merger = Fmp4TrackMerger(videoInit, audioInit)

        val videoSegs = (0 until 3).map { HlsSegment(index = it, url = "v$it", durationSec = 8.0, mediaSequence = it.toLong()) }
        val audioSegs = (0 until 4).map { HlsSegment(index = it, url = "a$it", durationSec = 6.0, mediaSequence = it.toLong()) }
        val audioOffset = videoSegs.size
        val ordered = ArrayList<Pair<Boolean, ByteArray>>()
        var vt = 0.0
        var at = 0.0
        val vq = ArrayDeque(videoSegs)
        val aq = ArrayDeque(audioSegs)
        while (vq.isNotEmpty() || aq.isNotEmpty()) {
            if (aq.isEmpty() || (vq.isNotEmpty() && vt <= at)) {
                val s = vq.removeFirst().also { vt += it.durationSec }
                ordered += false to segment("bild${s.index}")
            } else {
                val s = aq.removeFirst().let { it.copy(index = audioOffset + it.index) }.also { at += it.durationSec }
                ordered += true to segment("ton${s.index - audioOffset}")
            }
        }

        val combined = mutableListOf<ByteArray>()
        combined += merger.header
        for ((isAudio, rawSeg) in ordered) {
            combined += merger.fragment(rawSeg, isAudio = isAudio)
        }
        val data = combined.fold(ByteArray(0)) { acc, bytes -> acc + bytes }

        val top = boxes(data)
        assertEquals(listOf("ftyp", "moov") + List(7) { listOf("moof", "mdat") }.flatten(), top.map { it.first })
        val moov = boxes(top[1].second)
        val tracks = moov.filter { it.first == "trak" }.map { trak -> boxes(trak.second).first { it.first == "tkhd" }.second.int(12) }
        assertEquals(listOf(1, 2), tracks)
        assertEquals(listOf(1, 2), boxes(moov.first { it.first == "mvex" }.second).map { it.second.int(4) })

        val fragments = top.filter { it.first == "moof" }.map { boxes(it.second) }
        assertEquals((1..7).toList(), fragments.map { it.first { b -> b.first == "mfhd" }.second.int(4) })
        val trackOrder = fragments.map { boxes(it.first { b -> b.first == "traf" }.second).first().second.int(4) }
        assertEquals(listOf(1, 2, 2, 1, 2, 1, 2), trackOrder)
        assertEquals(
            listOf("bild0", "ton0", "ton1", "bild1", "ton2", "bild2", "ton3"),
            top.filter { it.first == "mdat" }.map { it.second.decodeToString() },
        )
    }

    @Test
    fun rejectsAudioWithoutAudioTrack() {
        val err = assertFailsWith<IllegalStateException> {
            Fmp4TrackMerger(init("vide"), init("vide"))
        }
        assertTrue(err.message.orEmpty().isNotBlank())
    }

    private fun init(handler: String): ByteArray = box("ftyp", "iso6".toByteArray()) + box(
        "moov",
        box("mvhd", ByteArray(96) + ints(2)) +
            box("mvex", box("trex", ints(0, 1, 1, 0, 0, 0))) +
            box(
                "trak",
                box("tkhd", ints(3, 0, 0, 1) + ByteArray(68)) +
                    box("mdia", box("hdlr", ints(0, 0) + handler.toByteArray() + ByteArray(12))),
            ),
    )

    private fun segment(content: String): ByteArray =
        box("styp", "msdh".toByteArray()) + box("sidx", ByteArray(36)) +
            box("moof", box("mfhd", ints(0, 99)) + box("traf", box("tfhd", ints(0x020000, 1)) + box("trun", ints(0, 0)))) +
            box("mdat", content.toByteArray())

    private fun ints(vararg values: Int): ByteArray =
        ByteBuffer.allocate(values.size * 4).also { buffer -> values.forEach(buffer::putInt) }.array()

    private fun box(type: String, content: ByteArray): ByteArray = ints(content.size + 8) + type.toByteArray() + content

    private fun ByteArray.int(position: Int): Int = ByteBuffer.wrap(this).getInt(position)

    private fun boxes(data: ByteArray): List<Pair<String, ByteArray>> {
        val found = ArrayList<Pair<String, ByteArray>>()
        var position = 0
        while (position < data.size) {
            val size = data.int(position)
            found += data.decodeToString(position + 4, position + 8) to data.copyOfRange(position + 8, position + size)
            position += size
        }
        return found
    }
}
