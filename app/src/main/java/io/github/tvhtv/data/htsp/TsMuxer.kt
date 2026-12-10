package io.github.tvhtv.data.htsp

import java.io.ByteArrayOutputStream

/**
 * Repackages HTSP elementary-stream packets into a minimal MPEG-TS stream (PAT + PMT + PES),
 * so ExoPlayer's mature TS extractor handles H.264/HEVC/MPEG-2, AAC/AC-3/E-AC-3/MP2 and
 * DVB subtitles exactly as it does for tvheadend's HTTP streams.
 *
 * Timestamps must be 90 kHz (subscribe with "90khz"=1).
 */
class TsMuxer(streams: List<HtsMsg>) {

    private class Es(
        val index: Int,
        val codec: String,
        val pid: Int,
        val streamType: Int,
        val streamId: Int,
        val descriptors: ByteArray,
        val isVideo: Boolean,
        val isSubtitle: Boolean,
        val meta: ByteArray?,
        var cc: Int = 0,
        var sentMeta: Boolean = false,
    )

    private val es: Map<Int, Es>
    private var patCc = 0
    private var pmtCc = 0
    private var pmtVersion = 0

    val hasVideo: Boolean
    val description: String

    init {
        var audioIdx = 0
        val list = streams.mapNotNull { s ->
            val index = s.int("index") ?: return@mapNotNull null
            val type = s.str("type") ?: return@mapNotNull null
            val pid = 0x100 + index
            val isAd = s.int("audio_type") == 3 || s.int("receiver_mix") == 1
            val lang = (if (isAd) "nar" else s.str("language"))?.takeIf { it.length == 3 }?.lowercase()
            val langDesc = lang?.let { byteArrayOf(0x0A, 4, it[0].code.toByte(), it[1].code.toByte(), it[2].code.toByte(), 0) } ?: ByteArray(0)
            val meta = s.bin("meta")
            when (type) {
                "H264" -> Es(index, type, pid, 0x1B, 0xE0, ByteArray(0), true, false, meta)
                "HEVC" -> Es(index, type, pid, 0x24, 0xE0, ByteArray(0), true, false, meta)
                "MPEG2VIDEO" -> Es(index, type, pid, 0x02, 0xE0, ByteArray(0), true, false, meta)
                "MPEG2AUDIO" -> Es(index, type, pid, 0x03, 0xC0 + (audioIdx++ and 0x1f), langDesc, false, false, null)
                "AAC" -> Es(index, type, pid, 0x0F, 0xC0 + (audioIdx++ and 0x1f), langDesc, false, false, null)
                "AC3" -> Es(index, type, pid, 0x81, 0xBD, langDesc, false, false, null)
                "EAC3" -> Es(index, type, pid, 0x87, 0xBD, langDesc, false, false, null)
                "DVBSUB" -> {
                    val l = lang ?: "und"
                    val comp = s.int("composition_id") ?: 1
                    val anc = s.int("ancillary_id") ?: comp
                    val subType = s.int("subtitling_type") ?: 0x10
                    val d = byteArrayOf(
                        0x59, 8, l[0].code.toByte(), l[1].code.toByte(), l[2].code.toByte(), subType.toByte(),
                        (comp shr 8).toByte(), comp.toByte(), (anc shr 8).toByte(), anc.toByte(),
                    )
                    Es(index, type, pid, 0x06, 0xBD, d, false, true, null)
                }
                else -> null // teletext, text subtitles, etc. are not passed through
            }
        }
        es = list.associateBy { it.index }
        hasVideo = list.any { it.isVideo }
        description = streams.joinToString { "${it.str("type")}${it.str("language")?.let { l -> "($l)" } ?: ""}" }
    }

    private val pcrPid: Int = es.values.firstOrNull { it.isVideo }?.pid ?: es.values.firstOrNull()?.pid ?: 0x1FFF

    /** PAT + PMT; written at the start of each generation and before every video keyframe. */
    fun psi(): ByteArray {
        val out = ByteArrayOutputStream(376)
        out.write(section(0, patCc++ and 0xf, patSection()))
        out.write(section(PMT_PID, pmtCc++ and 0xf, pmtSection()))
        return out.toByteArray()
    }

    /** Returns TS packets for one HTSP muxpkt, or null if the stream isn't carried. */
    fun packet(streamIndex: Int, pts: Long?, dts: Long?, payload: ByteArray, keyframe: Boolean): ByteArray? {
        val e = es[streamIndex] ?: return null
        val out = ByteArrayOutputStream(payload.size + payload.size / 184 * 4 + 400)
        if (e.isVideo && keyframe) out.write(psi())

        var data = payload
        if (e.isVideo && !e.sentMeta) {
            // Codec configuration (SPS/PPS) ahead of the first frame of each generation.
            e.meta?.let { annexB(e.codec, it) }?.let { data = it + data }
            e.sentMeta = true
        }
        if (e.codec == "H264" && !startsWithAud(data)) {
            // ExoPlayer splits H.264 frames on access unit delimiters; HTSP payloads don't carry them.
            data = H264_AUD + data
        }
        if (e.isSubtitle && (data.size < 2 || data[0].toInt() != 0x20 || data[1].toInt() != 0x00)) {
            data = byteArrayOf(0x20, 0x00) + data // DVB subtitle PES data_identifier + stream id
        }

        val p = pts ?: dts
        val d = if (dts != null && p != null && dts != p) dts else null
        val headerDataLen = when {
            p == null -> 0
            d == null -> 5
            else -> 10
        }
        val pesLenField = 3 + headerDataLen + data.size
        val pes = ByteArrayOutputStream(9 + headerDataLen + data.size)
        pes.write(0); pes.write(0); pes.write(1); pes.write(e.streamId)
        val len = if (pesLenField > 0xFFFF) 0 else pesLenField
        pes.write(len shr 8); pes.write(len and 0xff)
        pes.write(0x80 or if (e.isVideo && keyframe) 0x04 else 0) // marker bits, data_alignment
        pes.write(when { p == null -> 0x00; d == null -> 0x80; else -> 0xC0 })
        pes.write(headerDataLen)
        if (p != null) writeTimestamp(pes, if (d == null) 0x2 else 0x3, p)
        if (d != null) writeTimestamp(pes, 0x1, d)
        pes.write(data)

        writeTs(out, e, pes.toByteArray(), keyframe && e.isVideo)
        return out.toByteArray()
    }

    /** Clears per-generation state (continuity counters keep running; config blocks are re-sent). */
    fun resetForNewGeneration() {
        es.values.forEach { it.sentMeta = false }
    }

    private fun writeTimestamp(out: ByteArrayOutputStream, prefix: Int, ts90k: Long) {
        val t = ts90k and 0x1FFFFFFFFL
        out.write((prefix shl 4) or (((t shr 30) and 0x7).toInt() shl 1) or 1)
        out.write(((t shr 22) and 0xff).toInt())
        out.write((((t shr 15) and 0x7f).toInt() shl 1) or 1)
        out.write(((t shr 7) and 0xff).toInt())
        out.write(((t and 0x7f).toInt() shl 1) or 1)
    }

    private fun writeTs(out: ByteArrayOutputStream, e: Es, pes: ByteArray, randomAccess: Boolean) {
        var pos = 0
        var first = true
        while (pos < pes.size) {
            val remaining = pes.size - pos
            val needAf = (first && randomAccess) || remaining < 184
            val pkt = ByteArray(188)
            pkt[0] = 0x47
            pkt[1] = ((if (first) 0x40 else 0) or ((e.pid shr 8) and 0x1f)).toByte()
            pkt[2] = (e.pid and 0xff).toByte()
            var i = 4
            if (needAf) {
                val afFlags = if (first && randomAccess) 0x40 else 0x00
                // adaptation field: length byte + flags + stuffing, sized so payload fills the packet
                val payloadLen = minOf(remaining, 182)
                val afLen = 183 - payloadLen // bytes after the length byte
                pkt[3] = (0x30 or (e.cc and 0xf)).toByte()
                pkt[4] = afLen.toByte()
                if (afLen > 0) {
                    pkt[5] = afFlags.toByte()
                    for (j in 6 until 5 + afLen) pkt[j] = 0xFF.toByte()
                }
                i = 5 + afLen
                System.arraycopy(pes, pos, pkt, i, payloadLen)
                pos += payloadLen
            } else {
                pkt[3] = (0x10 or (e.cc and 0xf)).toByte()
                System.arraycopy(pes, pos, pkt, 4, 184)
                pos += 184
            }
            e.cc = (e.cc + 1) and 0xf
            first = false
            out.write(pkt)
        }
    }

    private fun patSection(): ByteArray = ByteArrayOutputStream().apply {
        write(0x00) // table_id
        val body = byteArrayOf(0x00, 0x01, (0xC1 or (pmtVersion shl 1)).toByte(), 0x00, 0x00, // ts id, version, section numbers
            0x00, 0x01, (0xE0 or (PMT_PID shr 8)).toByte(), (PMT_PID and 0xff).toByte())       // program 1 -> PMT pid
        val sectionLen = body.size + 4
        write(0xB0 or (sectionLen shr 8)); write(sectionLen and 0xff)
        write(body)
    }.toByteArray().withCrc()

    private fun pmtSection(): ByteArray {
        val loop = ByteArrayOutputStream()
        for (e in es.values.sortedBy { it.index }) {
            loop.write(e.streamType)
            loop.write(0xE0 or (e.pid shr 8)); loop.write(e.pid and 0xff)
            loop.write(0xF0 or (e.descriptors.size shr 8)); loop.write(e.descriptors.size and 0xff)
            loop.write(e.descriptors)
        }
        val body = ByteArrayOutputStream().apply {
            write(0x00); write(0x01)                                 // program_number
            write(0xC1 or (pmtVersion shl 1)); write(0x00); write(0x00)
            write(0xE0 or (pcrPid shr 8)); write(pcrPid and 0xff)    // PCR pid
            write(0xF0); write(0x00)                                 // program_info_length
            write(loop.toByteArray())
        }.toByteArray()
        val sectionLen = body.size + 4
        return ByteArrayOutputStream().apply {
            write(0x02)
            write(0xB0 or (sectionLen shr 8)); write(sectionLen and 0xff)
            write(body)
        }.toByteArray().withCrc()
    }

    /** Wraps a PSI section (with CRC) into one TS packet. */
    private fun section(pid: Int, cc: Int, sectionWithCrc: ByteArray): ByteArray {
        val pkt = ByteArray(188) { 0xFF.toByte() }
        pkt[0] = 0x47
        pkt[1] = (0x40 or (pid shr 8)).toByte()
        pkt[2] = (pid and 0xff).toByte()
        pkt[3] = (0x10 or cc).toByte()
        pkt[4] = 0 // pointer field
        System.arraycopy(sectionWithCrc, 0, pkt, 5, sectionWithCrc.size)
        return pkt
    }

    private fun ByteArray.withCrc(): ByteArray {
        val crc = crc32Mpeg(this)
        return this + byteArrayOf((crc ushr 24).toByte(), (crc ushr 16).toByte(), (crc ushr 8).toByte(), crc.toByte())
    }

    companion object {
        private const val PMT_PID = 0x1000
        private val H264_AUD = byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte())

        private fun startsWithAud(d: ByteArray): Boolean {
            val i = when {
                d.size > 4 && d[0].toInt() == 0 && d[1].toInt() == 0 && d[2].toInt() == 1 -> 3
                d.size > 5 && d[0].toInt() == 0 && d[1].toInt() == 0 && d[2].toInt() == 0 && d[3].toInt() == 1 -> 4
                else -> return false
            }
            return (d[i].toInt() and 0x1f) == 9
        }

        /** Codec config as Annex-B; converts an avcC record (H.264 extradata) if that's what we got. */
        internal fun annexB(codec: String, meta: ByteArray): ByteArray? {
            if (meta.isEmpty()) return null
            if (meta.size > 3 && meta[0].toInt() == 0 && meta[1].toInt() == 0) return meta // already start-code delimited
            if (codec != "H264" || meta[0].toInt() != 1 || meta.size < 7) return null
            val out = java.io.ByteArrayOutputStream()
            var p = 5
            fun copyNals(count: Int) {
                repeat(count) {
                    if (p + 2 > meta.size) return
                    val len = ((meta[p].toInt() and 0xff) shl 8) or (meta[p + 1].toInt() and 0xff)
                    p += 2
                    if (p + len > meta.size) return
                    out.write(byteArrayOf(0, 0, 0, 1)); out.write(meta, p, len)
                    p += len
                }
            }
            copyNals(meta[p++].toInt() and 0x1f)       // SPS
            if (p < meta.size) copyNals(meta[p++].toInt() and 0xff) // PPS
            return out.toByteArray().takeIf { it.isNotEmpty() }
        }

        private val CRC_TABLE = IntArray(256) { i ->
            var c = i shl 24
            repeat(8) { c = if (c and 0x80000000.toInt() != 0) (c shl 1) xor 0x04C11DB7 else c shl 1 }
            c
        }

        fun crc32Mpeg(data: ByteArray): Int {
            var crc = -1
            for (b in data) crc = (crc shl 8) xor CRC_TABLE[((crc ushr 24) xor (b.toInt() and 0xff)) and 0xff]
            return crc
        }
    }
}
