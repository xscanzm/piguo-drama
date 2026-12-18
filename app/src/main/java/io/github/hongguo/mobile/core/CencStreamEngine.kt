// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class StreamingNotSupportedException(message: String) : IOException(message)

interface RawRangeDataSource {
    /**
     * Opens at [offset] (with [length] == -1L meaning to end-of-stream).
     * Follows Media3 DataSource contract: returns remaining readable bytes (> 0) or -1L if unknown.
     */
    fun open(offset: Long, length: Long = -1L): Long
    fun read(buffer: ByteArray, offset: Int, length: Int): Int
    fun close()
}

class CencDecryptionPlan(
    val totalLength: Long,
    val moovOff: Long,
    val moovPatch: ByteArray,
    val prefixBytes: ByteArray?,
    val sampleOffsets: LongArray,
    val sampleLengths: IntArray,
    val sampleIvs: ByteArray
) {
    val moovEnd: Long = moovOff + moovPatch.size.toLong()
    val prefixEnd: Long = if (prefixBytes != null) prefixBytes.size.toLong() else -1L

    fun decryptInPlace(
        rawPos: Long,
        buffer: ByteArray,
        bufferOff: Int,
        length: Int,
        cipher: Cipher,
        keySpec: SecretKeySpec,
        ivScratch: ByteArray,
        blockScratch: ByteArray,
        decScratch: ByteArray
    ) {
        if (length <= 0 || sampleOffsets.isEmpty()) return
        val endPos = rawPos + length.toLong()
        val lastEnd = sampleOffsets.last() + sampleLengths.last().toLong()
        if (endPos <= sampleOffsets[0] || rawPos >= lastEnd) return

        var idx = findFirstSpanIndex(rawPos)
        while (idx < sampleOffsets.size) {
            val sOff = sampleOffsets[idx]
            if (sOff >= endPos) break
            val sEnd = sOff + sampleLengths[idx].toLong()
            val overlapStart = maxOf(rawPos, sOff)
            val overlapEnd = minOf(endPos, sEnd)
            if (overlapEnd > overlapStart) {
                val relOffset = overlapStart - sOff
                val count = (overlapEnd - overlapStart).toInt()
                val bufIdx = bufferOff + (overlapStart - rawPos).toInt()
                decryptSpanSlice(
                    buf = buffer,
                    bufIdx = bufIdx,
                    count = count,
                    spanIdx = idx,
                    relOffset = relOffset,
                    cipher = cipher,
                    keySpec = keySpec,
                    ivScratch = ivScratch,
                    blockScratch = blockScratch,
                    decScratch = decScratch
                )
            }
            idx++
        }
    }

    private fun findFirstSpanIndex(pos: Long): Int {
        val bs = Arrays.binarySearch(sampleOffsets, pos)
        if (bs >= 0) return bs
        val ins = -bs - 1
        if (ins > 0) {
            val prevIdx = ins - 1
            if (sampleOffsets[prevIdx] + sampleLengths[prevIdx].toLong() > pos) {
                return prevIdx
            }
        }
        return ins
    }

    private fun decryptSpanSlice(
        buf: ByteArray,
        bufIdx: Int,
        count: Int,
        spanIdx: Int,
        relOffset: Long,
        cipher: Cipher,
        keySpec: SecretKeySpec,
        ivScratch: ByteArray,
        blockScratch: ByteArray,
        decScratch: ByteArray
    ) {
        var blockIdx = relOffset ushr 4
        val byteInBlock = (relOffset and 0xFL).toInt()
        val ivBase = spanIdx * 16
        var pos = bufIdx
        var rem = count

        if (byteInBlock > 0) {
            val headLen = minOf(16 - byteInBlock, rem)
            fillCounterBe128(sampleIvs, ivBase, blockIdx, ivScratch)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(ivScratch))
            Arrays.fill(blockScratch, 0, byteInBlock, 0.toByte())
            System.arraycopy(buf, pos, blockScratch, byteInBlock, headLen)
            val totalBlockInput = byteInBlock + headLen
            val produced = cipher.doFinal(blockScratch, 0, totalBlockInput, decScratch, 0)
            if (produced < totalBlockInput) {
                error("AES-CTR 解密输出截断: expected=$totalBlockInput actual=$produced")
            }
            System.arraycopy(decScratch, byteInBlock, buf, pos, headLen)
            pos += headLen
            rem -= headLen
            blockIdx += 1L
        }

        while (rem > 0) {
            val chunk = minOf(rem, decScratch.size)
            val alignedChunk = if (rem > decScratch.size) chunk and 0xF.inv() else chunk
            fillCounterBe128(sampleIvs, ivBase, blockIdx, ivScratch)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(ivScratch))
            val produced = cipher.doFinal(buf, pos, alignedChunk, decScratch, 0)
            if (produced < alignedChunk) {
                error("AES-CTR 解密输出截断: expected=$alignedChunk actual=$produced")
            }
            System.arraycopy(decScratch, 0, buf, pos, alignedChunk)
            pos += alignedChunk
            rem -= alignedChunk
            blockIdx += (alignedChunk ushr 4).toLong()
        }
    }

    companion object {
        internal fun fillCounterBe128(
            baseIvSrc: ByteArray,
            baseIvOff: Int,
            blockDelta: Long,
            outIv16: ByteArray
        ) {
            System.arraycopy(baseIvSrc, baseIvOff, outIv16, 0, 16)
            if (blockDelta == 0L) return
            var carry = blockDelta
            // Add unsigned 64-bit blockDelta into 128-bit big-endian counter [0..15]
            for (byteIdx in 15 downTo 0) {
                if (carry == 0L) break
                val cur = outIv16[byteIdx].toInt() and 0xFF
                val add = carry and 0xFFL
                val sum = cur.toLong() + add
                outIv16[byteIdx] = (sum and 0xFFL).toByte()
                carry = (carry ushr 8) + (sum ushr 8)
            }
        }

        internal fun fromMoovResult(
            moovOff: Long,
            totalLength: Long,
            moovPatch: ByteArray,
            spans: List<Mp4CencDecryptor.EncryptedSpan>,
            prefixBeforeMoov: ByteArray?
        ): CencDecryptionPlan {
            val count = spans.size
            val offsets = LongArray(count)
            val lengths = IntArray(count)
            val ivs = ByteArray(count * 16)
            for (i in 0 until count) {
                val sp = spans[i]
                offsets[i] = sp.offset
                lengths[i] = sp.length
                System.arraycopy(sp.iv16, 0, ivs, i * 16, 16)
            }
            val mergedPrefix = if (prefixBeforeMoov != null && prefixBeforeMoov.size.toLong() == moovOff) {
                ByteArray(prefixBeforeMoov.size + moovPatch.size).also { out ->
                    System.arraycopy(prefixBeforeMoov, 0, out, 0, prefixBeforeMoov.size)
                    System.arraycopy(moovPatch, 0, out, prefixBeforeMoov.size, moovPatch.size)
                }
            } else {
                null
            }
            return CencDecryptionPlan(
                totalLength = totalLength,
                moovOff = moovOff,
                moovPatch = moovPatch,
                prefixBytes = mergedPrefix,
                sampleOffsets = offsets,
                sampleLengths = lengths,
                sampleIvs = ivs
            )
        }
    }
}

class CencPlanCache(private val maxEntries: Int = 24) {
    private val map = object : LinkedHashMap<String, CencDecryptionPlan>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CencDecryptionPlan>?): Boolean {
            return size > maxEntries
        }
    }

    @Synchronized
    fun get(key: String): CencDecryptionPlan? = map[key]

    @Synchronized
    fun put(key: String, plan: CencDecryptionPlan) {
        if (key.isBlank()) return
        map[key] = plan
    }

    @Synchronized
    fun remove(key: String) {
        map.remove(key)
    }

    @Synchronized
    fun clear() {
        map.clear()
    }
}

class CencStreamEngine(
    private val cacheKey: String,
    private val key16: ByteArray,
    private val planCache: CencPlanCache,
    private val rawSource: RawRangeDataSource
) {
    companion object {
        private const val MAX_HEADER_BOX_STEPS = 64
        private const val SMALL_PREFIX_LIMIT = 256L
        private const val DRAIN_BOX_LIMIT = 256L * 1024L
        private const val DEC_SCRATCH_BYTES = 64 * 1024
        private const val FLAG_END_OF_STREAM = -1
    }

    private val keySpec = SecretKeySpec(key16, "AES")
    private val cipher: Cipher by lazy { Cipher.getInstance("AES/CTR/NoPadding") }
    private val ivScratch = ByteArray(16)
    private val blockScratch = ByteArray(16)
    private val decScratch = ByteArray(DEC_SCRATCH_BYTES)

    private var activePlan: CencDecryptionPlan? = null
    private var curPos: Long = 0L
    private var bytesRemaining: Long = 0L
    private var rawOpened: Boolean = false
    private var rawCursor: Long = -1L
    private var opened: Boolean = false

    fun open(position: Long, length: Long = -1L): Long {
        require(position >= 0L) { "position must be non-negative: $position" }
        closeRawQuietly()
        val plan = ensurePlan()
        activePlan = plan

        if (position >= plan.totalLength) {
            curPos = position
            bytesRemaining = 0L
            opened = true
            return 0L
        }

        val avail = plan.totalLength - position
        val resolvedRem = if (length < 0L) avail else minOf(length, avail)
        curPos = position
        bytesRemaining = resolvedRem
        opened = true

        // If caller explicitly opens past the cached in-memory prefix/moov region, open upstream eagerly
        // so server HTTP/range errors surface cleanly on open() when expected.
        if (!isInMemoryRegion(plan, position)) {
            ensureRawAt(position)
        }
        return resolvedRem
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return FLAG_END_OF_STREAM
        val plan = activePlan ?: return FLAG_END_OF_STREAM
        if (curPos >= plan.totalLength) return FLAG_END_OF_STREAM

        val maxToRead = minOf(length.toLong(), bytesRemaining, plan.totalLength - curPos).toInt()
        if (maxToRead <= 0) return FLAG_END_OF_STREAM

        val prefix = plan.prefixBytes
        if (prefix != null && curPos < plan.prefixEnd) {
            val take = minOf(maxToRead, (plan.prefixEnd - curPos).toInt())
            System.arraycopy(prefix, curPos.toInt(), buffer, offset, take)
            curPos += take.toLong()
            bytesRemaining -= take.toLong()
            return take
        }

        if (curPos in plan.moovOff until plan.moovEnd) {
            val take = minOf(maxToRead, (plan.moovEnd - curPos).toInt())
            System.arraycopy(plan.moovPatch, (curPos - plan.moovOff).toInt(), buffer, offset, take)
            curPos += take.toLong()
            bytesRemaining -= take.toLong()
            return take
        }

        val rawLimit = if (curPos < plan.moovOff) {
            minOf(maxToRead.toLong(), plan.moovOff - curPos).toInt()
        } else {
            maxToRead
        }
        ensureRawAt(curPos)
        val n = rawSource.read(buffer, offset, rawLimit)
        if (n <= 0) {
            bytesRemaining = 0L
            return FLAG_END_OF_STREAM
        }
        rawCursor += n.toLong()
        plan.decryptInPlace(
            rawPos = curPos,
            buffer = buffer,
            bufferOff = offset,
            length = n,
            cipher = cipher,
            keySpec = keySpec,
            ivScratch = ivScratch,
            blockScratch = blockScratch,
            decScratch = decScratch
        )
        curPos += n.toLong()
        bytesRemaining -= n.toLong()
        return n
    }

    fun close() {
        opened = false
        bytesRemaining = 0L
        closeRawQuietly()
    }

    fun ensurePlanOnly(): CencDecryptionPlan {
        val plan = ensurePlan()
        closeRawQuietly()
        return plan
    }

    private fun isInMemoryRegion(plan: CencDecryptionPlan, pos: Long): Boolean {
        if (plan.prefixBytes != null && pos < plan.prefixEnd) return true
        return pos in plan.moovOff until plan.moovEnd
    }

    private fun ensureRawAt(pos: Long) {
        if (rawOpened && rawCursor == pos) return
        closeRawQuietly()
        val openedRem = rawSource.open(pos, -1L)
        if (pos > 0L && openedRem <= 0L) {
            rawSource.close()
            throw StreamingNotSupportedException("CDN 不支持 Range 分片读取 (offset=$pos)")
        }
        rawOpened = true
        rawCursor = pos
    }

    private fun closeRawQuietly() {
        if (rawOpened) {
            rawOpened = false
            rawCursor = -1L
            runCatching { rawSource.close() }
        }
    }

    private fun ensurePlan(): CencDecryptionPlan {
        planCache.get(cacheKey)?.let { return it }

        val rem0 = rawSource.open(0L, -1L)
        if (rem0 <= 0L) {
            runCatching { rawSource.close() }
            throw StreamingNotSupportedException("服务器未返回内容长度，无法流式解密")
        }
        rawOpened = true
        rawCursor = 0L
        val totalLen = rem0
        val hdrBuf = ByteArray(16)
        val prefixBos = ByteArrayOutputStream()
        var prefixContiguous = true
        var boxOff = 0L
        var steps = 0

        while (boxOff + 8L <= totalLen && steps < MAX_HEADER_BOX_STEPS) {
            steps++
            val gotHdr = readFullyInto(hdrBuf, 0, 8)
            if (!gotHdr) break
            var size = Mp4CencDecryptor.readU32(hdrBuf, 0)
            val typ = String(hdrBuf, 4, 4, StandardCharsets.ISO_8859_1)
            var hdr = 8
            if (size == 1L) {
                if (boxOff + 16L > totalLen || !readFullyInto(hdrBuf, 8, 8)) break
                size = Mp4CencDecryptor.readU64(hdrBuf, 8)
                hdr = 16
            } else if (size == 0L) {
                size = totalLen - boxOff
            }
            if (size < hdr.toLong() || boxOff + size > totalLen) break

            if (typ == "moov") {
                if (size !in 16L..Mp4CencDecryptor.MAX_HEADER_MOOV_BYTES) {
                    closeRawQuietly()
                    throw IllegalArgumentException("MP4 moov 大小异常: $size")
                }
                val moovBytes = ByteArray(size.toInt())
                System.arraycopy(hdrBuf, 0, moovBytes, 0, hdr)
                if (!readFullyInto(moovBytes, hdr, moovBytes.size - hdr)) {
                    closeRawQuietly()
                    throw IOException("读取 MP4 moov 索引意外结束")
                }
                val built = buildMoovPlanSafe(moovBytes, boxOff, totalLen)
                val prefixArr = if (prefixContiguous && prefixBos.size().toLong() == boxOff) {
                    prefixBos.toByteArray()
                } else null
                val plan = CencDecryptionPlan.fromMoovResult(
                    moovOff = built.moovOff,
                    totalLength = built.totalLength,
                    moovPatch = built.moovPatch,
                    spans = built.spans,
                    prefixBeforeMoov = prefixArr
                )
                planCache.put(cacheKey, plan)
                // Keep rawOpened parked at moovEnd (rawCursor == boxOff + size) so faststart passes straight into mdat!
                return plan
            }

            val bodyLen = size - hdr.toLong()
            if (size > DRAIN_BOX_LIMIT) {
                // Non-moov large box (e.g. mdat in tail-moov files): stop sequential read and jump by Range.
                closeRawQuietly()
                val tailPlan = scanTailMoovPlan(startOff = boxOff + size, totalLen = totalLen)
                planCache.put(cacheKey, tailPlan)
                return tailPlan
            }
            if (prefixContiguous && boxOff + size <= SMALL_PREFIX_LIMIT) {
                val body = ByteArray(bodyLen.toInt())
                if (!readFullyInto(body, 0, body.size)) break
                prefixBos.write(hdrBuf, 0, hdr)
                prefixBos.write(body)
            } else {
                prefixContiguous = false
                if (!drainExact(bodyLen)) break
            }
            boxOff += size
        }

        closeRawQuietly()
        throw StreamingNotSupportedException("未找到可用的 MP4 moov 盒")
    }

    private fun scanTailMoovPlan(startOff: Long, totalLen: Long): CencDecryptionPlan {
        var scanOff = startOff
        var steps = 0
        val hdrBuf = ByteArray(16)
        while (scanOff + 8L <= totalLen && steps < MAX_HEADER_BOX_STEPS) {
            steps++
            val probeLen = minOf(16L, totalLen - scanOff)
            val rem = rawSource.open(scanOff, probeLen)
            if (rem <= 0L) {
                runCatching { rawSource.close() }
                throw StreamingNotSupportedException("CDN 不支持 Range 探测 tail moov")
            }
            rawOpened = true
            rawCursor = scanOff
            val ok = readFullyInto(hdrBuf, 0, minOf(8, probeLen.toInt()))
            var hdr = 8
            var size = if (ok) Mp4CencDecryptor.readU32(hdrBuf, 0) else 0L
            val typ = if (ok) String(hdrBuf, 4, 4, StandardCharsets.ISO_8859_1) else ""
            if (ok && size == 1L && probeLen >= 16L) {
                if (!readFullyInto(hdrBuf, 8, 8)) {
                    closeRawQuietly()
                    break
                }
                size = Mp4CencDecryptor.readU64(hdrBuf, 8)
                hdr = 16
            } else if (ok && size == 0L) {
                size = totalLen - scanOff
            }
            closeRawQuietly()
            if (!ok || size < hdr.toLong() || scanOff + size > totalLen) break

            if (typ == "moov") {
                if (size !in 16L..Mp4CencDecryptor.MAX_HEADER_MOOV_BYTES) {
                    throw IllegalArgumentException("MP4 moov 大小异常: $size")
                }
                val moovRem = rawSource.open(scanOff, size)
                if (moovRem < size) {
                    runCatching { rawSource.close() }
                    throw StreamingNotSupportedException("CDN 无法完整返回 tail moov")
                }
                rawOpened = true
                rawCursor = scanOff
                val moovBytes = ByteArray(size.toInt())
                val readOk = readFullyInto(moovBytes, 0, moovBytes.size)
                closeRawQuietly()
                if (!readOk) throw IOException("读取 tail moov 索引意外结束")
                val built = buildMoovPlanSafe(moovBytes, scanOff, totalLen)
                return CencDecryptionPlan.fromMoovResult(
                    moovOff = built.moovOff,
                    totalLength = built.totalLength,
                    moovPatch = built.moovPatch,
                    spans = built.spans,
                    prefixBeforeMoov = null
                )
            }
            scanOff += size
        }
        throw StreamingNotSupportedException("未找到后置 MP4 moov 盒")
    }

    private fun buildMoovPlanSafe(
        moovBytes: ByteArray,
        moovOff: Long,
        totalLen: Long
    ): Mp4CencDecryptor.StreamingMoovBuildResult {
        return try {
            Mp4CencDecryptor.buildStreamingMoovPlan(moovBytes, moovOff, totalLen)
        } catch (s: StreamingNotSupportedException) {
            closeRawQuietly()
            throw s
        } catch (u: UnsupportedOperationException) {
            closeRawQuietly()
            throw StreamingNotSupportedException(u.message ?: "不支持流式解密")
        } catch (t: Throwable) {
            closeRawQuietly()
            throw t
        }
    }

    private fun readFullyInto(dst: ByteArray, off: Int, len: Int): Boolean {
        var done = 0
        while (done < len) {
            val n = rawSource.read(dst, off + done, len - done)
            if (n <= 0) return false
            rawCursor += n.toLong()
            done += n
        }
        return true
    }

    private fun drainExact(len: Long): Boolean {
        var rem = len
        val scratch = decScratch
        while (rem > 0L) {
            val want = minOf(rem, scratch.size.toLong()).toInt()
            val n = rawSource.read(scratch, 0, want)
            if (n <= 0) return false
            rawCursor += n.toLong()
            rem -= n.toLong()
        }
        return true
    }
}
