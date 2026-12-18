// SPDX-License-Identifier: GPL-3.0-only
// Streaming constant-memory CENC-AES-CTR MP4 sample decryptor & moov box rebuilder.
package io.github.hongguo.mobile.core

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object Mp4CencDecryptor {
    private val CONTAINER_TYPES = setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "dinf", "udta", "meta")
    private val PRUNED_TYPES = setOf("senc", "saio", "saiz", "sgpd", "sbgp")

    private const val MAX_MOOV_BYTES = 32L * 1024L * 1024L
    private const val MAX_TABLE_ENTRIES = 2_000_000
    private const val STREAM_BUFFER_SIZE = 64 * 1024

    internal data class TopBox(
        val typ: String,
        val off: Long,
        val size: Long,
        val hdr: Int
    )

    internal class Mp4Box(
        val typ: String,
        val off: Int,
        val size: Int,
        val hdr: Int,
        var children: List<Mp4Box>?
    )

    internal data class EncryptedSpan(
        val offset: Long,
        val length: Int,
        val iv16: ByteArray
    )

    internal data class ExtractedSpansResult(
        val spans: List<EncryptedSpan>,
        val sawEncryptedEntry: Boolean,
        val hasMvex: Boolean
    )

    internal data class StreamingMoovBuildResult(
        val moovOff: Long,
        val totalLength: Long,
        val moovPatch: ByteArray,
        val spans: List<EncryptedSpan>
    )

    internal fun readU32(data: ByteArray, off: Int): Long =
        ByteBuffer.wrap(data, off, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL

    internal fun readU64(data: ByteArray, off: Int): Long =
        ByteBuffer.wrap(data, off, 8).order(ByteOrder.BIG_ENDIAN).long

    internal fun writeU32(data: ByteArray, off: Int, value: Long) {
        ByteBuffer.wrap(data, off, 4).order(ByteOrder.BIG_ENDIAN).putInt(value.toInt())
    }

    internal fun writeU64(data: ByteArray, off: Int, value: Long) {
        ByteBuffer.wrap(data, off, 8).order(ByteOrder.BIG_ENDIAN).putLong(value)
    }

    internal const val MAX_HEADER_MOOV_BYTES = MAX_MOOV_BYTES

    private interface RandomReader {
        val length: Long
        fun readAt(offset: Long, dst: ByteArray, dstOff: Int, len: Int)
    }

    private class ByteArrayReader(private val data: ByteArray) : RandomReader {
        override val length: Long = data.size.toLong()
        override fun readAt(offset: Long, dst: ByteArray, dstOff: Int, len: Int) {
            System.arraycopy(data, offset.toInt(), dst, dstOff, len)
        }
    }

    private class RafReader(private val raf: RandomAccessFile) : RandomReader {
        override val length: Long = raf.length()
        override fun readAt(offset: Long, dst: ByteArray, dstOff: Int, len: Int) {
            raf.seek(offset)
            var done = 0
            while (done < len) {
                val n = raf.read(dst, dstOff + done, len - done)
                if (n <= 0) error("MP4 文件读取意外结束")
                done += n
            }
        }
    }

    private fun scanTopBoxes(reader: RandomReader): List<TopBox> {
        val total = reader.length
        val boxes = ArrayList<TopBox>()
        val hdrBuf = ByteArray(16)
        var off = 0L
        while (off + 8L <= total) {
            reader.readAt(off, hdrBuf, 0, 8)
            var size = readU32(hdrBuf, 0)
            val typ = String(hdrBuf, 4, 4, StandardCharsets.ISO_8859_1)
            var hdr = 8
            if (size == 1L) {
                if (off + 16L > total) break
                reader.readAt(off + 8L, hdrBuf, 8, 8)
                size = readU64(hdrBuf, 8)
                hdr = 16
            } else if (size == 0L) {
                size = total - off
            }
            if (size < hdr.toLong() || off + size > total) break
            boxes.add(TopBox(typ, off, size, hdr))
            off += size
        }
        return boxes
    }

    internal fun parseBoxes(data: ByteArray, start: Int, end: Int): List<Mp4Box> {
        val boxes = ArrayList<Mp4Box>()
        var off = start
        while (off + 8 <= end) {
            var size = readU32(data, off)
            val typ = String(data, off + 4, 4, StandardCharsets.ISO_8859_1)
            var hdr = 8
            if (size == 1L) {
                if (off + 16 > end) break
                size = readU64(data, off + 8)
                hdr = 16
            } else if (size == 0L) {
                size = (end - off).toLong()
            }
            if (size < hdr || size > (end - off).toLong()) break
            val sz = size.toInt()
            val children = if (typ in CONTAINER_TYPES) parseBoxes(data, off + hdr, off + sz) else null
            boxes.add(Mp4Box(typ, off, sz, hdr, children))
            off += sz
        }
        return boxes
    }

    private fun walkBoxes(boxes: List<Mp4Box>, out: MutableList<Mp4Box>) {
        for (b in boxes) {
            b.children?.let { walkBoxes(it, out) }
            out.add(b)
        }
    }

    private fun walkChildren(box: Mp4Box, out: MutableList<Mp4Box>) {
        for (c in box.children ?: emptyList()) {
            out.add(c)
            walkChildren(c, out)
        }
    }

    private fun clonePruned(box: Mp4Box): Mp4Box {
        val prunedChildren = box.children
            ?.filter { it.typ !in PRUNED_TYPES }
            ?.map { clonePruned(it) }
        return Mp4Box(box.typ, box.off, box.size, box.hdr, prunedChildren)
    }

    internal fun extractSpansWithFlags(
        moovBytes: ByteArray,
        moovTree: List<Mp4Box>,
        totalFileLen: Long
    ): ExtractedSpansResult {
        val allBoxes = ArrayList<Mp4Box>()
        walkBoxes(moovTree, allBoxes)
        val hasMvex = allBoxes.any { it.typ == "mvex" }
        var sawEncryptedEntry = false
        for (b in allBoxes) {
            if (b.typ == "stsd" && b.size >= 16) {
                val count = readU32(moovBytes, b.off + 12).toInt().coerceIn(0, 1024)
                var p = b.off + 16
                val stsdEnd = b.off + b.size
                for (i in 0 until count) {
                    if (p + 8 > stsdEnd) break
                    val esizeLong = readU32(moovBytes, p)
                    if (esizeLong < 8L || p + esizeLong > stsdEnd) break
                    val etyp = String(moovBytes, p + 4, 4, StandardCharsets.ISO_8859_1)
                    if (etyp == "encv" || etyp == "enca") {
                        sawEncryptedEntry = true
                        break
                    }
                    p += esizeLong.toInt()
                }
            }
        }
        val stbls = allBoxes.filter { it.typ == "stbl" }
        val spans = ArrayList<EncryptedSpan>()

        for (stbl in stbls) {
            val children = stbl.children ?: continue
            val stsz = children.firstOrNull { it.typ == "stsz" } ?: continue
            val stco = children.firstOrNull { it.typ == "stco" }
            val co64 = children.firstOrNull { it.typ == "co64" }
            if (stco == null && co64 == null) continue
            val stsc = children.firstOrNull { it.typ == "stsc" } ?: continue
            val senc = children.firstOrNull { it.typ == "senc" } ?: continue

            if (stsz.size < 20) continue
            val ss = readU32(moovBytes, stsz.off + 12)
            val nLong = readU32(moovBytes, stsz.off + 16)
            require(nLong in 0L..MAX_TABLE_ENTRIES.toLong()) { "MP4 stsz 条目数异常: $nLong" }
            val n = nLong.toInt()
            if (ss == 0L) {
                require(20L + nLong * 4L <= stsz.size.toLong()) { "MP4 stsz 数据截断" }
            }
            val sizes = IntArray(n) { i ->
                val rawSz = if (ss == 0L) readU32(moovBytes, stsz.off + 20 + i * 4) else ss
                require(rawSz in 0L..Int.MAX_VALUE.toLong()) { "MP4 sample 大小异常: $rawSz" }
                rawSz.toInt()
            }

            val chunkOffs: LongArray
            if (stco != null) {
                if (stco.size < 16) continue
                val ncLong = readU32(moovBytes, stco.off + 12)
                require(ncLong in 0L..MAX_TABLE_ENTRIES.toLong() && 16L + ncLong * 4L <= stco.size.toLong()) {
                    "MP4 stco 数据异常"
                }
                val nc = ncLong.toInt()
                chunkOffs = LongArray(nc) { i -> readU32(moovBytes, stco.off + 16 + i * 4) }
            } else {
                val c64 = co64!!
                if (c64.size < 16) continue
                val ncLong = readU32(moovBytes, c64.off + 12)
                require(ncLong in 0L..MAX_TABLE_ENTRIES.toLong() && 16L + ncLong * 8L <= c64.size.toLong()) {
                    "MP4 co64 数据异常"
                }
                val nc = ncLong.toInt()
                chunkOffs = LongArray(nc) { i -> readU64(moovBytes, c64.off + 16 + i * 8) }
            }
            val nc = chunkOffs.size

            if (stsc.size < 16) continue
            val nsLong = readU32(moovBytes, stsc.off + 12)
            require(nsLong in 0L..MAX_TABLE_ENTRIES.toLong() && 16L + nsLong * 12L <= stsc.size.toLong()) {
                "MP4 stsc 数据异常"
            }
            val ns = nsLong.toInt()
            val stscFirst = IntArray(ns)
            val stscSpc = IntArray(ns)
            for (i in 0 until ns) {
                val fc = readU32(moovBytes, stsc.off + 16 + i * 12)
                val spc = readU32(moovBytes, stsc.off + 20 + i * 12)
                require(fc in 1L..Int.MAX_VALUE.toLong() && spc in 0L..MAX_TABLE_ENTRIES.toLong()) {
                    "MP4 stsc 索引异常"
                }
                stscFirst[i] = fc.toInt()
                stscSpc[i] = spc.toInt()
            }

            if (senc.size < 16) continue
            val sencFlags = readU32(moovBytes, senc.off + 8) and 0xFFFFFFL
            if ((sencFlags and 0x02L) != 0L) {
                throw UnsupportedOperationException("暂不支持 subsample 加密片源")
            }
            val scLong = readU32(moovBytes, senc.off + 12)
            require(scLong in 0L..MAX_TABLE_ENTRIES.toLong()) { "MP4 senc 条目数异常: $scLong" }
            val sc = scLong.toInt()
            val sencPayload = senc.size - 16
            val ivSize = if (sc > 0 && sencPayload >= sc.toLong() * 16L) 16 else 8

            val chunkSpc = IntArray(nc) { 1 }
            for (i in 0 until ns) {
                val fc = stscFirst[i]
                val spc = stscSpc[i]
                val nxt = if (i + 1 < ns) stscFirst[i + 1] else (nc + 1)
                for (ci in (fc - 1) until minOf(nxt - 1, nc)) {
                    if (ci >= 0) chunkSpc[ci] = spc
                }
            }

            val sampleOffs = LongArray(n)
            var si = 0
            for (ci in 0 until nc) {
                var off = chunkOffs[ci]
                val spc = chunkSpc[ci]
                for (s in 0 until spc) {
                    if (si >= n) break
                    sampleOffs[si] = off
                    off += sizes[si].toLong()
                    si++
                }
            }

            val count = minOf(si, sc)
            require(count.toLong() * ivSize.toLong() <= sencPayload.toLong()) { "MP4 senc 数据截断" }
            for (i in 0 until count) {
                val off = sampleOffs[i]
                val sz = sizes[i]
                if (off < 0L || sz <= 0 || off + sz.toLong() > totalFileLen) continue
                val ivBuf = ByteArray(16)
                System.arraycopy(moovBytes, senc.off + 16 + i * ivSize, ivBuf, 0, ivSize)
                spans.add(EncryptedSpan(off, sz, ivBuf))
            }
        }

        spans.sortBy { it.offset }
        return ExtractedSpansResult(spans = spans, sawEncryptedEntry = sawEncryptedEntry, hasMvex = hasMvex)
    }

    private fun rebuildMoov(
        moovBytes: ByteArray,
        moovFileOff: Long,
        moovFileSize: Long,
        moovTree: List<Mp4Box>,
        shiftChunkOffsets: Boolean = true
    ): ByteArray {
        val moovBox = moovTree.firstOrNull { it.typ == "moov" } ?: error("no moov box")
        val tree = clonePruned(moovBox)
        val all = ArrayList<Mp4Box>()
        walkChildren(tree, all)

        val patches = HashMap<Int, ByteArray>()
        for (b in all) {
            if (b.typ == "stsd") {
                require(b.size >= 16) { "MP4 stsd 头部截断" }
                val content = b.off + 8
                val countLong = readU32(moovBytes, content + 4)
                require(countLong in 0L..1024L) { "MP4 stsd 条目数异常: $countLong" }
                val count = countLong.toInt()
                var p = content + 8
                val stsdEnd = b.off + b.size
                val entries = ArrayList<ByteArray>(count)
                for (i in 0 until count) {
                    require(p + 8 <= stsdEnd) { "MP4 stsd sample entry 越界" }
                    val esizeLong = readU32(moovBytes, p)
                    require(esizeLong in 8L..(stsdEnd - p).toLong()) { "MP4 stsd entry 大小异常" }
                    val esize = esizeLong.toInt()
                    val etyp = String(moovBytes, p + 4, 4, StandardCharsets.ISO_8859_1)
                    if (etyp == "encv" || etyp == "enca") {
                        val hdrSize = if (etyp == "encv") 78 else 28
                        require(8 + hdrSize <= esize) { "MP4 加密 sample entry 截断" }
                        val children = parseBoxes(moovBytes, p + 8 + hdrSize, p + esize)
                        var newType = "mp4a"
                        if (etyp == "encv") {
                            val sinf = children.firstOrNull { it.typ == "sinf" }
                            val frma = sinf?.let {
                                parseBoxes(moovBytes, it.off + it.hdr, it.off + it.size)
                                    .firstOrNull { c -> c.typ == "frma" }
                            }
                            val original = if (frma != null && frma.size == frma.hdr + 4) {
                                String(moovBytes, frma.off + frma.hdr, 4, StandardCharsets.ISO_8859_1)
                            } else null
                            val hasAvc = children.any { it.typ == "avcC" }
                            val hasHevc = children.any { it.typ == "hvcC" }
                            newType = original ?: when {
                                hasAvc && !hasHevc -> "avc1"
                                hasHevc && !hasAvc -> "hvc1"
                                else -> error("无法确定加密视频的原始编码")
                            }
                            require(newType in setOf("avc1", "avc3", "hvc1", "hev1")) { "不支持的视频编码: $newType" }
                        }
                        val entry = ByteArray(8 + hdrSize)
                        val typeBytes = newType.toByteArray(StandardCharsets.ISO_8859_1)
                        System.arraycopy(typeBytes, 0, entry, 4, 4)
                        System.arraycopy(moovBytes, p + 8, entry, 8, hdrSize)
                        val extraBos = ByteArrayOutputStream()
                        for (child in children) {
                            if (child.typ != "sinf") {
                                extraBos.write(moovBytes, child.off, child.size)
                            }
                        }
                        val extra = extraBos.toByteArray()
                        val fullEntry = ByteHelpers.concat(entry, extra)
                        writeU32(fullEntry, 0, fullEntry.size.toLong())
                        entries.add(fullEntry)
                    } else {
                        entries.add(moovBytes.copyOfRange(p, p + esize))
                    }
                    p += esize
                }
                val stsdHdr = ByteArray(16)
                System.arraycopy(moovBytes, b.off, stsdHdr, 0, 16)
                writeU32(stsdHdr, 12, entries.size.toLong())
                val fullStsd = ByteHelpers.concat(stsdHdr, *entries.toTypedArray())
                writeU32(fullStsd, 0, fullStsd.size.toLong())
                patches[b.off] = fullStsd
            }
        }

        fun serialize(box: Mp4Box): ByteArray {
            val ch = box.children ?: return patches[box.off] ?: moovBytes.copyOfRange(box.off, box.off + box.size)
            val bos = ByteArrayOutputStream()
            for (c in ch) bos.write(serialize(c))
            val body = bos.toByteArray()
            val hdrb = moovBytes.copyOfRange(box.off, box.off + box.hdr)
            if (box.hdr == 8) {
                writeU32(hdrb, 0, (8 + body.size).toLong())
            } else {
                writeU32(hdrb, 0, 1L)
                ByteBuffer.wrap(hdrb, 8, 8).order(ByteOrder.BIG_ENDIAN).putLong(16L + body.size)
            }
            return ByteHelpers.concat(hdrb, body)
        }

        val first = serialize(tree)
        if (!shiftChunkOffsets) {
            return first
        }
        val delta = moovFileSize - first.size.toLong()
        val moovEnd = moovFileOff + moovFileSize
        for (b in all) {
            if (b.typ == "stco" && b.size >= 16) {
                val nc = readU32(moovBytes, b.off + 12).toInt()
                if (16L + nc.toLong() * 4L <= b.size.toLong()) {
                    for (i in 0 until nc) {
                        val v = readU32(moovBytes, b.off + 16 + i * 4)
                        if (v >= moovEnd && v >= delta) {
                            writeU32(moovBytes, b.off + 16 + i * 4, v - delta)
                        }
                    }
                }
            } else if (b.typ == "co64" && b.size >= 16) {
                val nc = readU32(moovBytes, b.off + 12).toInt()
                if (16L + nc.toLong() * 8L <= b.size.toLong()) {
                    for (i in 0 until nc) {
                        val v = readU64(moovBytes, b.off + 16 + i * 8)
                        if (v >= moovEnd && v >= delta) {
                            writeU64(moovBytes, b.off + 16 + i * 8, v - delta)
                        }
                    }
                }
            }
        }
        return serialize(tree)
    }

    internal fun buildStreamingMoovPlan(
        moovBytes: ByteArray,
        moovOff: Long,
        totalLength: Long
    ): StreamingMoovBuildResult {
        require(moovBytes.size.toLong() in 16L..MAX_MOOV_BYTES) { "MP4 moov 大小异常: ${moovBytes.size}" }
        val moovTree = parseBoxes(moovBytes, 0, moovBytes.size)
        val extracted = extractSpansWithFlags(moovBytes, moovTree, totalLength)
        if (extracted.hasMvex) {
            throw StreamingNotSupportedException("暂不支持分段 fMP4 流式解密")
        }
        if (extracted.sawEncryptedEntry && extracted.spans.isEmpty()) {
            throw StreamingNotSupportedException("MP4 缺少可用 CENC 样本索引")
        }
        val rebuilt = rebuildMoov(
            moovBytes = moovBytes,
            moovFileOff = moovOff,
            moovFileSize = moovBytes.size.toLong(),
            moovTree = moovTree,
            shiftChunkOffsets = false
        )
        val delta = moovBytes.size - rebuilt.size
        val moovPatch = when {
            delta == 0 -> rebuilt
            delta >= 8 -> ByteArray(moovBytes.size).also { out ->
                System.arraycopy(rebuilt, 0, out, 0, rebuilt.size)
                writeU32(out, rebuilt.size, delta.toLong())
                out[rebuilt.size + 4] = 'f'.code.toByte()
                out[rebuilt.size + 5] = 'r'.code.toByte()
                out[rebuilt.size + 6] = 'e'.code.toByte()
                out[rebuilt.size + 7] = 'e'.code.toByte()
            }
            else -> throw StreamingNotSupportedException("MP4 moov 差值无法原位对齐: $delta")
        }
        return StreamingMoovBuildResult(
            moovOff = moovOff,
            totalLength = totalLength,
            moovPatch = moovPatch,
            spans = extracted.spans
        )
    }

    private fun copyPlainRange(
        reader: RandomReader,
        out: OutputStream,
        start: Long,
        end: Long,
        buf: ByteArray
    ) {
        var pos = start
        while (pos < end) {
            val chunk = minOf(buf.size.toLong(), end - pos).toInt()
            reader.readAt(pos, buf, 0, chunk)
            out.write(buf, 0, chunk)
            pos += chunk.toLong()
        }
    }

    private fun decryptStreamed(reader: RandomReader, key16: ByteArray, out: OutputStream) {
        val total = reader.length
        val topBoxes = scanTopBoxes(reader)
        val moovBox = topBoxes.firstOrNull { it.typ == "moov" } ?: error("no moov box found in MP4")
        require(moovBox.size in 16L..MAX_MOOV_BYTES) { "MP4 moov 大小异常: ${moovBox.size}" }

        val moovBytes = ByteArray(moovBox.size.toInt())
        reader.readAt(moovBox.off, moovBytes, 0, moovBytes.size)
        val moovTree = parseBoxes(moovBytes, 0, moovBytes.size)
        val spans = extractSpansWithFlags(moovBytes, moovTree, total).spans
        val newMoov = rebuildMoov(moovBytes, moovBox.off, moovBox.size, moovTree, shiftChunkOffsets = true)

        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        val keySpec = SecretKeySpec(key16, "AES")
        val inBuf = ByteArray(STREAM_BUFFER_SIZE)
        val outBuf = ByteArray(STREAM_BUFFER_SIZE + 32)
        var spanIdx = 0

        for (box in topBoxes) {
            if (box.typ == "moov") {
                out.write(newMoov)
                val boxEnd = box.off + box.size
                while (spanIdx < spans.size && spans[spanIdx].offset < boxEnd) {
                    spanIdx++
                }
                continue
            }

            var cursor = box.off
            val boxEnd = box.off + box.size
            while (spanIdx < spans.size && spans[spanIdx].offset < boxEnd) {
                val span = spans[spanIdx]
                if (span.offset + span.length.toLong() <= cursor) {
                    spanIdx++
                    continue
                }
                val effectiveStart = maxOf(cursor, span.offset)
                if (effectiveStart > cursor) {
                    copyPlainRange(reader, out, cursor, effectiveStart, inBuf)
                    cursor = effectiveStart
                }
                val effectiveEnd = minOf(boxEnd, span.offset + span.length.toLong())
                if (effectiveStart == span.offset && effectiveEnd == span.offset + span.length.toLong()) {
                    cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(span.iv16))
                    var rem = span.length
                    var readPos = effectiveStart
                    while (rem > 0) {
                        val chunk = minOf(inBuf.size, rem)
                        reader.readAt(readPos, inBuf, 0, chunk)
                        val produced = cipher.update(inBuf, 0, chunk, outBuf, 0)
                        if (produced > 0) out.write(outBuf, 0, produced)
                        readPos += chunk.toLong()
                        rem -= chunk
                    }
                    val tail = cipher.doFinal(outBuf, 0)
                    if (tail > 0) out.write(outBuf, 0, tail)
                    cursor = effectiveEnd
                }
                spanIdx++
            }
            if (cursor < boxEnd) {
                copyPlainRange(reader, out, cursor, boxEnd, inBuf)
            }
        }
    }

    fun decryptBytes(data: ByteArray, key16: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size)
        decryptStreamed(ByteArrayReader(data), key16, out)
        return out.toByteArray()
    }

    fun decryptFile(inputFile: File, outputFile: File, key16: ByteArray) {
        RandomAccessFile(inputFile, "r").use { raf ->
            BufferedOutputStream(outputFile.openOutputStreamEnsuringParent(), STREAM_BUFFER_SIZE).use { out ->
                decryptStreamed(RafReader(raf), key16, out)
            }
        }
    }
}
