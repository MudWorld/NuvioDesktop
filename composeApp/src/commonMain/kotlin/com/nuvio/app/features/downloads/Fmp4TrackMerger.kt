package com.nuvio.app.features.downloads

/**
 * WatchParty: some hosters (VOE) send picture and sound as two separate HLS streams. Both are fragmented MP4, so
 * they fit into one file without converting anything: one common header with both tracks, followed by the
 * fragments of both streams. Only the track number of the sound has to change, because both streams count from 1.
 */
internal class Fmp4TrackMerger(videoInit: ByteArray, audioInit: ByteArray) {
    private val audioTrackId: Int
    private var fragmentNumber = 0

    /** Header of the common file, to be written first. */
    val header: ByteArray

    init {
        val video = moovOf(videoInit)
        val audio = moovOf(audioInit)
        val videoTracks = children(videoInit, video).filter { it.type == "trak" }
        val audioTrack = children(audioInit, audio).firstOrNull { track ->
            track.type == "trak" && children(audioInit, track).firstOrNull { it.type == "mdia" }
                ?.let { mdia -> children(audioInit, mdia).firstOrNull { it.type == "hdlr" } }
                ?.let { hdlr -> audioInit.decodeToString(hdlr.body + 8, hdlr.body + 12) == "soun" } == true
        } ?: error("Keine Tonspur im Ton-Stream gefunden")
        val sourceAudioId = trackId(audioInit, audioTrack)
        audioTrackId = videoTracks.maxOf { trackId(videoInit, it) } + 1

        val trak = audioInit.copyOfRange(audioTrack.start, audioTrack.end)
        val tkhd = children(trak, boxes(trak, 0, trak.size).first()).first { it.type == "tkhd" }
        writeInt(trak, trackIdPosition(trak, tkhd), audioTrackId)

        val trex = children(audioInit, audio).firstOrNull { it.type == "mvex" }
            ?.let { mvex -> children(audioInit, mvex).firstOrNull { it.type == "trex" && readInt(audioInit, it.body + 4) == sourceAudioId } }
            ?.let { audioInit.copyOfRange(it.start, it.end) }
            ?: error("Ton-Stream ist kein fragmentiertes MP4")
        writeInt(trex, 12, audioTrackId)

        val moovParts = children(videoInit, video).map { child ->
            val bytes = videoInit.copyOfRange(child.start, child.end)
            when (child.type) {
                // next_track_ID is the last field
                "mvhd" -> bytes.also { writeInt(it, it.size - 4, audioTrackId + 1) }
                "mvex" -> box("mvex", listOf(videoInit.copyOfRange(child.body, child.end), trex))
                else -> bytes
            }
        }
        val before = boxes(videoInit, 0, videoInit.size).filter { it.type == "ftyp" }
            .map { videoInit.copyOfRange(it.start, it.end) }
        header = join(before + box("moov", moovParts + trak))
    }

    /**
     * Makes one downloaded segment fit the common file. Call it in the order the segments are written. The index
     * of the single stream (sidx) is left out: its positions are wrong in the common file.
     */
    fun fragment(segment: ByteArray, isAudio: Boolean): ByteArray {
        val parts = ArrayList<ByteArray>()
        var moofStart = -1
        for (box in boxes(segment, 0, segment.size)) {
            when (box.type) {
                "moof" -> {
                    moofStart = box.start
                    adjustMoof(segment, box, isAudio)
                }
                // moof and mdat stay together, with everything between them: the sample positions count from moof
                "mdat" -> if (moofStart >= 0) {
                    parts += segment.copyOfRange(moofStart, box.end)
                    moofStart = -1
                }
            }
        }
        if (parts.isEmpty()) error("HLS-Segment enthält keine MP4-Daten")
        return join(parts)
    }

    private fun adjustMoof(data: ByteArray, moof: Box, isAudio: Boolean) {
        for (child in children(data, moof)) {
            when (child.type) {
                "mfhd" -> writeInt(data, child.body + 4, ++fragmentNumber)
                "traf" -> {
                    val tfhd = children(data, child).first { it.type == "tfhd" }
                    if (readInt(data, tfhd.body) and 1 != 0) error("MP4 mit festen Dateipositionen wird nicht unterstützt")
                    if (isAudio) writeInt(data, tfhd.body + 4, audioTrackId)
                }
            }
        }
    }

    private class Box(val type: String, val start: Int, val body: Int, val end: Int)

    private companion object {
        fun moovOf(init: ByteArray): Box =
            boxes(init, 0, init.size).firstOrNull { it.type == "moov" } ?: error("MP4-Kopf fehlt im HLS-Stream")

        fun children(data: ByteArray, parent: Box): List<Box> = boxes(data, parent.body, parent.end)

        fun boxes(data: ByteArray, from: Int, to: Int): List<Box> {
            val found = ArrayList<Box>()
            var position = from
            while (position + 8 <= to) {
                var body = position + 8
                val size = when (val short = readInt(data, position).toLong() and 0xFFFFFFFFL) {
                    0L -> (to - position).toLong()
                    1L -> {
                        if (position + 16 > to) error("Beschädigtes MP4-Segment")
                        body = position + 16
                        (readInt(data, position + 8).toLong() shl 32) or (readInt(data, position + 12).toLong() and 0xFFFFFFFFL)
                    }
                    else -> short
                }
                if (size < body - position || size > to - position) error("Beschädigtes MP4-Segment")
                val end = position + size.toInt()
                found += Box(data.decodeToString(position + 4, position + 8), position, body, end)
                position = end
            }
            return found
        }

        fun trackId(data: ByteArray, trak: Box): Int =
            readInt(data, trackIdPosition(data, children(data, trak).first { it.type == "tkhd" }))

        /** Version 1 has 64 bit dates in front of the track number. */
        fun trackIdPosition(data: ByteArray, tkhd: Box): Int = tkhd.body + if (data[tkhd.body].toInt() == 1) 20 else 12

        fun box(type: String, content: List<ByteArray>): ByteArray {
            val head = ByteArray(8)
            writeInt(head, 0, 8 + content.sumOf { it.size })
            type.encodeToByteArray().copyInto(head, 4)
            return join(listOf(head) + content)
        }

        fun join(parts: List<ByteArray>): ByteArray {
            val joined = ByteArray(parts.sumOf { it.size })
            var position = 0
            for (part in parts) {
                part.copyInto(joined, position)
                position += part.size
            }
            return joined
        }

        fun readInt(data: ByteArray, position: Int): Int =
            ((data[position].toInt() and 0xFF) shl 24) or ((data[position + 1].toInt() and 0xFF) shl 16) or
                ((data[position + 2].toInt() and 0xFF) shl 8) or (data[position + 3].toInt() and 0xFF)

        fun writeInt(data: ByteArray, position: Int, value: Int) {
            for (i in 0 until 4) data[position + i] = (value ushr (24 - 8 * i)).toByte()
        }
    }
}
