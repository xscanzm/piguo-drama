// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import io.github.hongguo.mobile.player.AUDIO_DUCK_MULTIPLIER
import io.github.hongguo.mobile.player.AUDIO_FOCUS_GAIN
import io.github.hongguo.mobile.player.AUDIO_FOCUS_LOSS
import io.github.hongguo.mobile.player.AUDIO_FOCUS_LOSS_TRANSIENT
import io.github.hongguo.mobile.player.AUDIO_FOCUS_LOSS_TRANSIENT_CAN_DUCK
import io.github.hongguo.mobile.player.AudioFocusPlatformBridge
import io.github.hongguo.mobile.player.AudioFocusRequestResult
import io.github.hongguo.mobile.player.PlaybackAudioFocusController
import io.github.hongguo.mobile.player.PlayerPageRole
import io.github.hongguo.mobile.player.attachPlaybackRefererRetry
import io.github.hongguo.mobile.player.effectivePlaybackVolume
import io.github.hongguo.mobile.player.isForegroundSafeToPreload
import io.github.hongguo.mobile.player.resolvePlayerPageRole
import io.github.hongguo.mobile.player.resolveStandbyTargetPage
import io.github.hongguo.mobile.player.shouldRequestAudioFocus
import io.github.hongguo.mobile.ui.components.FullscreenEpisodeSwipeAction
import io.github.hongguo.mobile.ui.components.FullscreenVerticalZone
import io.github.hongguo.mobile.ui.components.resolveFullscreenVerticalSwipeAction
import io.github.hongguo.mobile.ui.components.resolveFullscreenVerticalZone
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class StreamingCencAndStandbyTest {

    private class RecordingRawRangeDataSource(
        private val data: ByteArray,
        private val supportRanges: Boolean = true,
        private val returnUnknownLengthOnFullOpen: Boolean = false
    ) : RawRangeDataSource {
        val openCalls = mutableListOf<Pair<Long, Long>>()
        var totalBytesRead: Long = 0L
            private set

        private var cursor: Int = 0
        private var end: Int = 0
        private var isOpen: Boolean = false

        override fun open(offset: Long, length: Long): Long {
            if (!supportRanges && offset > 0L) {
                isOpen = false
                return -1L
            }
            openCalls.add(offset to length)
            if (returnUnknownLengthOnFullOpen && offset == 0L && length < 0L) {
                cursor = 0
                end = data.size
                isOpen = true
                return -1L
            }
            if (offset >= data.size.toLong()) {
                cursor = data.size
                end = data.size
                isOpen = true
                return 0L
            }
            val start = offset.toInt()
            val avail = data.size - start
            val rem = if (length < 0L) avail else minOf(length.toInt(), avail)
            cursor = start
            end = start + rem
            isOpen = true
            return rem.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (!isOpen || cursor >= end) return -1
            val take = minOf(length, end - cursor)
            System.arraycopy(data, cursor, buffer, offset, take)
            cursor += take
            totalBytesRead += take.toLong()
            return take
        }

        override fun close() {
            isOpen = false
        }
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val total = 8 + payload.size
        val out = ByteArray(total)
        ByteBuffer.wrap(out, 0, 4).order(ByteOrder.BIG_ENDIAN).putInt(total)
        System.arraycopy(type.toByteArray(StandardCharsets.ISO_8859_1), 0, out, 4, 4)
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    private fun fullBox(type: String, versionFlags: Int, payload: ByteArray): ByteArray {
        val inner = ByteArray(4 + payload.size)
        ByteBuffer.wrap(inner, 0, 4).order(ByteOrder.BIG_ENDIAN).putInt(versionFlags)
        System.arraycopy(payload, 0, inner, 4, payload.size)
        return box(type, inner)
    }

    private fun aesCtr(key16: ByteArray, iv16: ByteArray, input: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key16, "AES"), IvParameterSpec(iv16))
        return cipher.doFinal(input)
    }

    private data class BuiltCencFixture(
        val fileBytes: ByteArray,
        val videoChunkOffsets: List<Long>,
        val videoSamples: List<ByteArray>,
        val audioChunkOffsets: List<Long>,
        val audioSamples: List<ByteArray>
    )

    private fun buildSyntheticFixture(
        key16: ByteArray,
        videoSamples: List<ByteArray>,
        videoIvs: List<ByteArray>,
        audioSamples: List<ByteArray> = emptyList(),
        leadingFreeSize: Int = 0,
        tailMoov: Boolean = false,
        useCo64: Boolean = false,
        videoSamplesPerChunk: Int = 1,
        includeMvex: Boolean = false,
        sencFlags: Int = 0,
        omitSenc: Boolean = false,
        mdatPaddingBytes: Int = 0,
        plainTrackOnly: Boolean = false
    ): BuiltCencFixture {
        val rng = SecureRandom(ByteArray(8) { (it + 11).toByte() })
        val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000isom".toByteArray(StandardCharsets.ISO_8859_1))
        val leadFree = if (leadingFreeSize >= 8) box("free", ByteArray(leadingFreeSize - 8)) else ByteArray(0)

        val encVideoSamples = if (plainTrackOnly) {
            videoSamples
        } else {
            videoSamples.mapIndexed { idx, plain ->
                val rawIv = videoIvs[idx]
                val iv16 = ByteArray(16).apply { System.arraycopy(rawIv, 0, this, 0, rawIv.size) }
                aesCtr(key16, iv16, plain)
            }
        }

        val gapBetween = ByteArray(97).also { rng.nextBytes(it) }
        val mdatPad = if (mdatPaddingBytes > 0) ByteArray(mdatPaddingBytes).also { rng.nextBytes(it) } else ByteArray(0)
        val mdatPayloadBos = ByteArrayOutputStream()
        val videoRelOffsets = ArrayList<Long>()
        val audioRelOffsets = ArrayList<Long>()

        if (mdatPad.isNotEmpty()) {
            mdatPayloadBos.write(mdatPad)
        }
        var idx = 0
        while (idx < encVideoSamples.size) {
            videoRelOffsets.add(8L + mdatPayloadBos.size().toLong())
            for (s in 0 until videoSamplesPerChunk) {
                if (idx >= encVideoSamples.size) break
                mdatPayloadBos.write(encVideoSamples[idx])
                idx++
            }
            mdatPayloadBos.write(gapBetween)
        }
        for (aud in audioSamples) {
            audioRelOffsets.add(8L + mdatPayloadBos.size().toLong())
            mdatPayloadBos.write(aud)
            mdatPayloadBos.write(gapBetween)
        }
        val mdat = box("mdat", mdatPayloadBos.toByteArray())

        fun buildMoov(mdatBaseOff: Long): ByteArray {
            val frma = box("frma", "avc1".toByteArray(StandardCharsets.ISO_8859_1))
            val sinf = box("sinf", frma)
            val entryHeader = ByteArray(78)
            val videoStsdEntry = if (plainTrackOnly) {
                box("avc1", entryHeader)
            } else {
                box("encv", ByteHelpers.concat(entryHeader, sinf))
            }
            val videoStsd = fullBox(
                "stsd",
                0,
                ByteHelpers.concat(
                    ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(1).array(),
                    videoStsdEntry
                )
            )

            val stszBuf = ByteBuffer.allocate(12 + videoSamples.size * 4).order(ByteOrder.BIG_ENDIAN)
            stszBuf.putInt(0)
            stszBuf.putInt(videoSamples.size)
            for (s in videoSamples) stszBuf.putInt(s.size)
            val videoStsz = fullBox("stsz", 0, stszBuf.array())

            val videoStsc = fullBox(
                "stsc",
                0,
                ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
                    putInt(1)
                    putInt(1)
                    putInt(videoSamplesPerChunk)
                    putInt(1)
                }.array()
            )

            val videoChunkBox = if (useCo64) {
                val b = ByteBuffer.allocate(4 + videoRelOffsets.size * 8).order(ByteOrder.BIG_ENDIAN)
                b.putInt(videoRelOffsets.size)
                for (r in videoRelOffsets) b.putLong(mdatBaseOff + r)
                fullBox("co64", 0, b.array())
            } else {
                val b = ByteBuffer.allocate(4 + videoRelOffsets.size * 4).order(ByteOrder.BIG_ENDIAN)
                b.putInt(videoRelOffsets.size)
                for (r in videoRelOffsets) b.putInt((mdatBaseOff + r).toInt())
                fullBox("stco", 0, b.array())
            }

            val videoStblChildren = ArrayList<ByteArray>().apply {
                add(videoStsd)
                add(videoStsz)
                add(videoStsc)
                add(videoChunkBox)
                if (!plainTrackOnly && !omitSenc) {
                    val ivBos = ByteArrayOutputStream()
                    for (iv in videoIvs) ivBos.write(iv)
                    val sencHeader = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(videoIvs.size).array()
                    add(fullBox("senc", sencFlags, ByteHelpers.concat(sencHeader, ivBos.toByteArray())))
                }
            }
            val videoTrak = box("trak", box("mdia", box("minf", box("stbl", ByteHelpers.concat(*videoStblChildren.toTypedArray())))))

            val moovChildren = ArrayList<ByteArray>()
            moovChildren.add(box("mvhd", ByteArray(100)))
            moovChildren.add(videoTrak)

            if (audioSamples.isNotEmpty()) {
                val mp4a = box("mp4a", ByteArray(28))
                val audStsd = fullBox(
                    "stsd",
                    0,
                    ByteHelpers.concat(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(1).array(), mp4a)
                )
                val audStszBuf = ByteBuffer.allocate(12 + audioSamples.size * 4).order(ByteOrder.BIG_ENDIAN)
                audStszBuf.putInt(0)
                audStszBuf.putInt(audioSamples.size)
                for (s in audioSamples) audStszBuf.putInt(s.size)
                val audStsz = fullBox("stsz", 0, audStszBuf.array())
                val audStsc = fullBox(
                    "stsc",
                    0,
                    ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
                        putInt(1)
                        putInt(1)
                        putInt(1)
                        putInt(1)
                    }.array()
                )
                val audCo = ByteBuffer.allocate(4 + audioRelOffsets.size * 4).order(ByteOrder.BIG_ENDIAN).apply {
                    putInt(audioRelOffsets.size)
                    for (r in audioRelOffsets) putInt((mdatBaseOff + r).toInt())
                }.array()
                val audTrak = box("trak", box("mdia", box("minf", box("stbl", ByteHelpers.concat(audStsd, audStsz, audStsc, fullBox("stco", 0, audCo))))))
                moovChildren.add(audTrak)
            }

            if (includeMvex) {
                moovChildren.add(box("mvex", fullBox("mehd", 0, ByteArray(4))))
            }

            return box("moov", ByteHelpers.concat(*moovChildren.toTypedArray()))
        }

        val fullBytes: ByteArray
        val finalMdatOff: Long
        if (tailMoov) {
            finalMdatOff = (ftyp.size + leadFree.size).toLong()
            val moov = buildMoov(finalMdatOff)
            fullBytes = ByteHelpers.concat(ftyp, leadFree, mdat, moov)
        } else {
            val preMoovOff = (ftyp.size + leadFree.size).toLong()
            val probeMoov = buildMoov(0L)
            finalMdatOff = preMoovOff + probeMoov.size.toLong()
            val realMoov = buildMoov(finalMdatOff)
            require(realMoov.size == probeMoov.size)
            fullBytes = ByteHelpers.concat(ftyp, leadFree, realMoov, mdat)
        }

        return BuiltCencFixture(
            fileBytes = fullBytes,
            videoChunkOffsets = videoRelOffsets.map { finalMdatOff + it },
            videoSamples = videoSamples,
            audioChunkOffsets = audioRelOffsets.map { finalMdatOff + it },
            audioSamples = audioSamples
        )
    }

    private fun readFullViaEngine(engine: CencStreamEngine, chunkSize: Int): ByteArray {
        val rem = engine.open(0L, -1L)
        assertTrue(rem > 0L)
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(chunkSize)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n < 0) break
            assertTrue(n > 0)
            bos.write(buf, 0, n)
        }
        engine.close()
        assertEquals(rem.toInt(), bos.size())
        return bos.toByteArray()
    }

    private fun randomBytes(seed: Int, size: Int): ByteArray {
        val out = ByteArray(size)
        for (i in 0 until size) {
            out[i] = ((seed * 31 + i * 17) and 0xFF).toByte()
        }
        return out
    }

    @Test
    fun faststartMixedTrackStream_matchesPlainSamplesWithZeroShiftAndSingleOpen() {
        val key = ByteArray(16) { (it + 0x20).toByte() }
        val v0 = randomBytes(1, 513)
        val v1 = randomBytes(2, 1024)
        val a0 = randomBytes(3, 277)
        val a1 = randomBytes(4, 333)
        val iv0 = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val iv1 = byteArrayOf(9, 10, 11, 12, 13, 14, 15, 16)

        val fixture = buildSyntheticFixture(
            key16 = key,
            videoSamples = listOf(v0, v1),
            videoIvs = listOf(iv0, iv1),
            audioSamples = listOf(a0, a1)
        )
        val raw = RecordingRawRangeDataSource(fixture.fileBytes)
        val engine = CencStreamEngine("ep_fast", key, CencPlanCache(), raw)
        val streamed = readFullViaEngine(engine, 4096)

        // Zero-Shift keeps total file length identical & mdat at original offset via 1 single linear HTTP open.
        assertEquals(fixture.fileBytes.size, streamed.size)
        assertEquals(1, raw.openCalls.size)

        val boxes = Mp4CencDecryptor.parseBoxes(streamed, 0, streamed.size)
        val types = boxes.map { it.typ }
        assertTrue(types.contains("ftyp"))
        assertTrue(types.contains("moov"))
        assertTrue(types.contains("free"))
        assertTrue(types.contains("mdat"))

        // Plain audio and decrypted video sit at the exact original offsets.
        assertArrayEquals(v0, streamed.copyOfRange(fixture.videoChunkOffsets[0].toInt(), fixture.videoChunkOffsets[0].toInt() + v0.size))
        assertArrayEquals(v1, streamed.copyOfRange(fixture.videoChunkOffsets[1].toInt(), fixture.videoChunkOffsets[1].toInt() + v1.size))
        assertArrayEquals(a0, streamed.copyOfRange(fixture.audioChunkOffsets[0].toInt(), fixture.audioChunkOffsets[0].toInt() + a0.size))
        assertArrayEquals(a1, streamed.copyOfRange(fixture.audioChunkOffsets[1].toInt(), fixture.audioChunkOffsets[1].toInt() + a1.size))

        // Offline decryptBytes still succeeds as fallback equivalence on encrypted fixture.
        val offlineDecrypted = Mp4CencDecryptor.decryptBytes(fixture.fileBytes, key)
        assertTrue(offlineDecrypted.size < streamed.size)
        assertFalse(String(streamed, StandardCharsets.ISO_8859_1).contains("encv"))
        assertTrue(String(streamed, StandardCharsets.ISO_8859_1).contains("avc1"))
    }

    @Test
    fun chunkedReads_allBlockSizesAndUnalignedSeeks_matchByteForByte() {
        val key = ByteArray(16) { (it * 5 + 3).toByte() }
        val v0 = randomBytes(7, 67)
        val v1 = randomBytes(8, 255)
        val a0 = randomBytes(9, 41)
        val fixture = buildSyntheticFixture(
            key16 = key,
            videoSamples = listOf(v0, v1),
            videoIvs = listOf(byteArrayOf(1, 0, 0, 0, 0, 0, 0, 1), byteArrayOf(2, 0, 0, 0, 0, 0, 0, 2)),
            audioSamples = listOf(a0)
        )

        val baseline = readFullViaEngine(
            CencStreamEngine("k_base", key, CencPlanCache(), RecordingRawRangeDataSource(fixture.fileBytes)),
            65536
        )

        for (chunk in listOf(1, 7, 15, 16, 17, 65536)) {
            val out = readFullViaEngine(
                CencStreamEngine("k_$chunk", key, CencPlanCache(), RecordingRawRangeDataSource(fixture.fileBytes)),
                chunk
            )
            assertArrayEquals("Mismatch for chunkSize=$chunk", baseline, out)
        }

        val planCache = CencPlanCache()
        val seekEngine = CencStreamEngine("k_seek", key, planCache, RecordingRawRangeDataSource(fixture.fileBytes))
        val seekPoints = listOf(
            0L to 19L,
            28L to 50L,
            fixture.videoChunkOffsets[0] + 1L to 37L,
            fixture.videoChunkOffsets[0] + 19L to 40L,
            fixture.videoChunkOffsets[1] - 10L to 120L,
            fixture.audioChunkOffsets[0] + 3L to 30L,
            (baseline.size - 12).toLong() to 64L
        )
        for ((pos, reqLen) in seekPoints) {
            val rem = seekEngine.open(pos, reqLen)
            val expectedLen = minOf(reqLen, baseline.size.toLong() - pos).toInt()
            assertEquals(expectedLen.toLong(), rem)
            val got = ByteArray(expectedLen)
            var readTotal = 0
            val tmp = ByteArray(7)
            while (readTotal < expectedLen) {
                val n = seekEngine.read(tmp, 0, tmp.size)
                assertTrue(n > 0)
                System.arraycopy(tmp, 0, got, readTotal, n)
                readTotal += n
            }
            assertEquals(-1, seekEngine.read(tmp, 0, tmp.size))
            assertArrayEquals("Seek mismatch at pos=$pos", baseline.copyOfRange(pos.toInt(), pos.toInt() + expectedLen), got)
        }
        assertEquals(0L, seekEngine.open(baseline.size.toLong(), -1L))
        assertEquals(-1, seekEngine.read(ByteArray(8), 0, 8))
        seekEngine.close()
    }

    @Test
    fun aesCtr128BitCarryAcrossLower64Bits_decryptsMultiBlockAndSeekAccurately() {
        val key = ByteArray(16) { (0xA0 + it).toByte() }
        // 16-byte IV where lower 64 bits are 0xFFFFFFFFFFFFFFFF so block 1 overflows into upper 64 bits!
        val carryIv16 = byteArrayOf(
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01,
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()
        )
        val multiBlockPlain = randomBytes(42, 71) // 5 AES blocks
        val fixture = buildSyntheticFixture(
            key16 = key,
            videoSamples = listOf(multiBlockPlain),
            videoIvs = listOf(carryIv16)
        )
        val engine = CencStreamEngine("k_carry", key, CencPlanCache(), RecordingRawRangeDataSource(fixture.fileBytes))
        val full = readFullViaEngine(engine, 13)
        val vOff = fixture.videoChunkOffsets[0].toInt()
        assertArrayEquals(multiBlockPlain, full.copyOfRange(vOff, vOff + multiBlockPlain.size))

        // Mid-block seek into block 2 (offset +35) after carry has crossed lower 64-bit boundary
        val seekEngine = CencStreamEngine("k_carry", key, CencPlanCache(), RecordingRawRangeDataSource(fixture.fileBytes))
        val subOff = vOff.toLong() + 35L
        val want = multiBlockPlain.size - 35
        assertEquals(want.toLong(), seekEngine.open(subOff, want.toLong()))
        val slice = ByteArray(want)
        assertEquals(want, seekEngine.read(slice, 0, want))
        assertArrayEquals(multiBlockPlain.copyOfRange(35, multiBlockPlain.size), slice)
        seekEngine.close()
    }

    @Test
    fun co64AndMultiSampleChunks_decryptAccurately() {
        val key = ByteArray(16) { (0x50 + it).toByte() }
        val s0 = randomBytes(1, 13)
        val s1 = randomBytes(2, 32)
        val s2 = randomBytes(3, 7)
        val fixture = buildSyntheticFixture(
            key16 = key,
            videoSamples = listOf(s0, s1, s2),
            videoIvs = listOf(
                byteArrayOf(1, 1, 1, 1, 1, 1, 1, 1),
                byteArrayOf(2, 2, 2, 2, 2, 2, 2, 2),
                byteArrayOf(3, 3, 3, 3, 3, 3, 3, 3)
            ),
            useCo64 = true,
            videoSamplesPerChunk = 3
        )
        val streamed = readFullViaEngine(
            CencStreamEngine("k_co64", key, CencPlanCache(), RecordingRawRangeDataSource(fixture.fileBytes)),
            1024
        )
        val chunkOff = fixture.videoChunkOffsets[0].toInt()
        assertArrayEquals(s0, streamed.copyOfRange(chunkOff, chunkOff + 13))
        assertArrayEquals(s1, streamed.copyOfRange(chunkOff + 13, chunkOff + 45))
        assertArrayEquals(s2, streamed.copyOfRange(chunkOff + 45, chunkOff + 52))
    }

    @Test
    fun tailMoov_skipsReadingMdatDuringOpenAndSupportsRandomSeek() {
        val key = ByteArray(16) { (0x33 + it).toByte() }
        val v0 = randomBytes(5, 95)
        val v1 = randomBytes(6, 129)
        val fixture = buildSyntheticFixture(
            key16 = key,
            videoSamples = listOf(v0, v1),
            videoIvs = listOf(byteArrayOf(7, 0, 0, 0, 0, 0, 0, 1), byteArrayOf(7, 0, 0, 0, 0, 0, 0, 2)),
            tailMoov = true,
            mdatPaddingBytes = 320 * 1024
        )
        val raw = RecordingRawRangeDataSource(fixture.fileBytes)
        val cache = CencPlanCache()
        val engine = CencStreamEngine("k_tail", key, cache, raw)
        val total = engine.open(0L, -1L)
        assertEquals(fixture.fileBytes.size.toLong(), total)
        // Must have jumped past 320KB mdat without reading it!
        assertTrue("Expected < 16KB read during tail-moov open, got ${raw.totalBytesRead}", raw.totalBytesRead < 16_384L)
        engine.close()

        // Second engine hits PlanCache: opening mid-mdat must NEVER re-open offset 0 or moov!
        val raw2 = RecordingRawRangeDataSource(fixture.fileBytes)
        val engine2 = CencStreamEngine("k_tail", key, cache, raw2)
        val v1Off = fixture.videoChunkOffsets[1]
        assertEquals(v1.size.toLong() - 5L, engine2.open(v1Off + 5L, v1.size.toLong() - 5L))
        assertEquals(1, raw2.openCalls.size)
        assertEquals(v1Off + 5L, raw2.openCalls[0].first)
        val buf = ByteArray(v1.size - 5)
        assertEquals(buf.size, engine2.read(buf, 0, buf.size))
        assertArrayEquals(v1.copyOfRange(5, v1.size), buf)
        engine2.close()
    }

    @Test
    fun plainMp4DeltaZeroProducesExactPrefixWithoutFreeAndUnsupportedLayoutsFailCleanly() {
        val key = ByteArray(16)
        val plainOnly = buildSyntheticFixture(
            key16 = key,
            videoSamples = listOf(randomBytes(1, 32)),
            videoIvs = emptyList(),
            plainTrackOnly = true
        )
        val plainStream = readFullViaEngine(
            CencStreamEngine("k_plain", key, CencPlanCache(), RecordingRawRangeDataSource(plainOnly.fileBytes)),
            4096
        )
        assertArrayEquals(plainOnly.fileBytes, plainStream)

        // Subsample encryption (flags = 2) -> StreamingNotSupportedException
        val sub = buildSyntheticFixture(
            key16 = key,
            videoSamples = listOf(randomBytes(2, 32)),
            videoIvs = listOf(ByteArray(8)),
            sencFlags = 2
        )
        expectStreamingNotSupported {
            CencStreamEngine("k_sub", key, CencPlanCache(), RecordingRawRangeDataSource(sub.fileBytes)).open(0L, -1L)
        }

        // Fragmented mvex -> StreamingNotSupportedException
        val mvex = buildSyntheticFixture(
            key16 = key,
            videoSamples = listOf(randomBytes(3, 32)),
            videoIvs = listOf(ByteArray(8)),
            includeMvex = true
        )
        expectStreamingNotSupported {
            CencStreamEngine("k_mvex", key, CencPlanCache(), RecordingRawRangeDataSource(mvex.fileBytes)).open(0L, -1L)
        }

        // Encrypted entry missing senc -> StreamingNotSupportedException
        val noSenc = buildSyntheticFixture(
            key16 = key,
            videoSamples = listOf(randomBytes(4, 32)),
            videoIvs = listOf(ByteArray(8)),
            omitSenc = true
        )
        expectStreamingNotSupported {
            CencStreamEngine("k_nosenc", key, CencPlanCache(), RecordingRawRangeDataSource(noSenc.fileBytes)).open(0L, -1L)
        }

        // Unknown Content-Length -> StreamingNotSupportedException
        expectStreamingNotSupported {
            CencStreamEngine(
                "k_unknown",
                key,
                CencPlanCache(),
                RecordingRawRangeDataSource(sub.fileBytes, returnUnknownLengthOnFullOpen = true)
            ).open(0L, -1L)
        }

        // Tail moov without server Range support -> StreamingNotSupportedException
        val tailNoRange = buildSyntheticFixture(
            key16 = key,
            videoSamples = listOf(randomBytes(6, 32)),
            videoIvs = listOf(ByteArray(8)),
            tailMoov = true,
            mdatPaddingBytes = 300 * 1024
        )
        expectStreamingNotSupported {
            CencStreamEngine(
                "k_norange",
                key,
                CencPlanCache(),
                RecordingRawRangeDataSource(tailNoRange.fileBytes, supportRanges = false)
            ).open(0L, -1L)
        }
    }

    private inline fun expectStreamingNotSupported(block: () -> Unit) {
        try {
            block()
            fail("Expected StreamingNotSupportedException")
        } catch (_: StreamingNotSupportedException) {
            // Expected
        }
    }

    @Test
    fun playerRolePlanner_selectsAdjacentStandbyFocusVolumeAndPreloadGate() {
        // Middle page resting or scrolling forward targets page + 1
        assertEquals(2, resolveStandbyTargetPage(currentPage = 1, pageCount = 10, currentPageOffsetFraction = 0f, allowStandby = true))
        assertEquals(2, resolveStandbyTargetPage(currentPage = 1, pageCount = 10, currentPageOffsetFraction = 0.05f, allowStandby = true))

        // Dragging backward from middle page prepares page - 1
        assertEquals(0, resolveStandbyTargetPage(currentPage = 1, pageCount = 10, currentPageOffsetFraction = -0.05f, allowStandby = true))
        // Dragging backward on page 0 falls back cleanly to page 1
        assertEquals(1, resolveStandbyTargetPage(currentPage = 0, pageCount = 10, currentPageOffsetFraction = -0.05f, allowStandby = true))

        // Last page resting has no next standby page; disallowed or single page returns null
        assertNull(resolveStandbyTargetPage(currentPage = 9, pageCount = 10, currentPageOffsetFraction = 0f, allowStandby = true))
        assertNull(resolveStandbyTargetPage(currentPage = 1, pageCount = 10, currentPageOffsetFraction = 0f, allowStandby = false))
        assertNull(resolveStandbyTargetPage(currentPage = 0, pageCount = 1, currentPageOffsetFraction = 0f, allowStandby = true))

        assertEquals(PlayerPageRole.ACTIVE, resolvePlayerPageRole(page = 3, activePage = 3, standbyPage = 4, routePlaybackAllowed = true, allowStandby = true))
        assertEquals(PlayerPageRole.HOT_STANDBY, resolvePlayerPageRole(page = 4, activePage = 3, standbyPage = 4, routePlaybackAllowed = true, allowStandby = true))
        assertEquals(PlayerPageRole.INACTIVE, resolvePlayerPageRole(page = 5, activePage = 3, standbyPage = 4, routePlaybackAllowed = true, allowStandby = true))
        assertEquals(PlayerPageRole.INACTIVE, resolvePlayerPageRole(page = 3, activePage = 3, standbyPage = 4, routePlaybackAllowed = false, allowStandby = true))
        assertEquals(PlayerPageRole.INACTIVE, resolvePlayerPageRole(page = 4, activePage = 3, standbyPage = 4, routePlaybackAllowed = true, allowStandby = false))

        assertTrue(shouldRequestAudioFocus(PlayerPageRole.ACTIVE))
        assertFalse(shouldRequestAudioFocus(PlayerPageRole.HOT_STANDBY))
        assertFalse(shouldRequestAudioFocus(PlayerPageRole.INACTIVE))

        assertEquals(0.7f, effectivePlaybackVolume(PlayerPageRole.ACTIVE, 0.7f), 0.001f)
        assertEquals(0f, effectivePlaybackVolume(PlayerPageRole.HOT_STANDBY, 1.0f), 0.001f)
        assertEquals(0f, effectivePlaybackVolume(PlayerPageRole.INACTIVE, 1.0f), 0.001f)

        // Preload gate blocks while loading or buffered ahead < 3.5s, releases once >= 3.5s or paused/error/local
        assertFalse(isForegroundSafeToPreload(isLoading = true, hasError = false, isUserPaused = false, isLocalFile = false, firstFrameRendered = false, bufferedAheadMs = 5_000L))
        assertFalse(isForegroundSafeToPreload(isLoading = false, hasError = false, isUserPaused = false, isLocalFile = false, firstFrameRendered = false, bufferedAheadMs = 5_000L))
        assertFalse(isForegroundSafeToPreload(isLoading = false, hasError = false, isUserPaused = false, isLocalFile = false, firstFrameRendered = true, bufferedAheadMs = 2_000L))
        assertTrue(isForegroundSafeToPreload(isLoading = false, hasError = false, isUserPaused = false, isLocalFile = false, firstFrameRendered = true, bufferedAheadMs = 3_500L))
        assertTrue(isForegroundSafeToPreload(isLoading = true, hasError = false, isUserPaused = true, isLocalFile = false, firstFrameRendered = false, bufferedAheadMs = 0L))
        assertTrue(isForegroundSafeToPreload(isLoading = false, hasError = true, isUserPaused = false, isLocalFile = false, firstFrameRendered = false, bufferedAheadMs = 0L))
        assertTrue(isForegroundSafeToPreload(isLoading = false, hasError = false, isUserPaused = false, isLocalFile = true, firstFrameRendered = false, bufferedAheadMs = 0L))
    }

    @Test
    fun playbackRefererRetry_retries403OnceWithoutWireHeaderPollution() {
        val seenHeaders = mutableListOf<Map<String, List<String>>>()
        val client = attachPlaybackRefererRetry(OkHttpClient.Builder())
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                seenHeaders.add(req.headers.toMultimap())
                val status = if (req.header("Referer").isNullOrEmpty()) 403 else 200
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(status)
                    .message(if (status == 200) "OK" else "Forbidden")
                    .body("ok".toResponseBody("text/plain".toMediaType()))
                    .build()
            })
            .build()

        // Empty Referer -> 403 -> retries once with novelquickapp.com Referer -> 200, with no X-Hg-Retry-* leaked headers
        client.newCall(Request.Builder().url("https://example.com/v.mp4").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        assertEquals(2, seenHeaders.size)
        assertNull(seenHeaders[0]["Referer"])
        assertEquals(listOf("https://novelquickapp.com/"), seenHeaders[1]["Referer"])
        assertFalse(seenHeaders.any { hdrs -> hdrs.keys.any { it.startsWith("X-Hg-", ignoreCase = true) } })

        // Repeated 403 even after alternate Referer only retries once (stops after 2 calls total)
        var callCount = 0
        val always403 = attachPlaybackRefererRetry(OkHttpClient.Builder())
            .addInterceptor(Interceptor { chain ->
                callCount++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(403)
                    .message("Forbidden")
                    .body(ByteArray(0).toResponseBody(null))
                    .build()
            })
            .build()
        always403.newCall(Request.Builder().url("https://example.com/v2.mp4").header("Referer", "https://a.test/").get().build()).execute().use { resp ->
            assertEquals(403, resp.code)
        }
        assertEquals(2, callCount)
    }

    @Test
    fun playbackAudioFocusController_transfersBetweenAdjacentPlayersWithoutSelfLoss() {
        var nextResult = AudioFocusRequestResult.GRANTED
        var reqCount = 0
        var abandonCount = 0
        var lastGen = 0L
        var lastListener: ((Long, Int) -> Unit)? = null
        var staleGen = 0L
        var staleListener: ((Long, Int) -> Unit)? = null
        var pendingDeferred: (() -> Unit)? = null
        var cancelledDeferred = 0
        val bridge = object : AudioFocusPlatformBridge {
            override fun requestGain(requestGen: Long, listener: (Long, Int) -> Unit): AudioFocusRequestResult {
                reqCount++
                staleGen = lastGen
                staleListener = lastListener
                lastGen = requestGen
                lastListener = listener
                return nextResult
            }
            override fun abandon() {
                abandonCount++
            }
            override fun scheduleDeferredAbandon(delayMs: Long, action: () -> Unit) {
                pendingDeferred = action
            }
            override fun cancelDeferredAbandon() {
                if (pendingDeferred != null) {
                    cancelledDeferred++
                    pendingDeferred = null
                }
            }
        }
        val playWhenReady = mutableMapOf("p1" to false, "p2" to false)
        val volumes = mutableMapOf<String, Float>()
        val yielded = mutableListOf<String>()
        val paused = mutableListOf<String>()
        val resumed = mutableListOf<String>()
        val controller = PlaybackAudioFocusController<String>(
            bridge = bridge,
            onYieldPreviousPlayer = { prev ->
                yielded.add(prev)
                playWhenReady[prev] = false
                volumes[prev] = 0f
            },
            onPausePlayer = { p ->
                paused.add(p)
                playWhenReady[p] = false
            },
            onResumePlayer = { p ->
                resumed.add(p)
                playWhenReady[p] = true
            },
            onVolumeMultiplier = { p, mult -> volumes[p] = mult },
            isPlayerPlayWhenReady = { p -> playWhenReady[p] == true }
        )

        // 1. Activate Ep 1 -> acquires system focus once
        assertTrue(controller.activate("p1"))
        playWhenReady["p1"] = true
        assertEquals(1, reqCount)
        assertEquals(0, abandonCount)
        assertTrue(controller.isOwner("p1"))

        // 2. Promote Ep 2 BEFORE Ep 1 deactivates -> yields Ep 1 synchronously, reuses system focus
        assertTrue(controller.activate("p2"))
        playWhenReady["p2"] = true
        assertEquals(listOf("p1"), yielded)
        assertEquals(1, reqCount)
        assertEquals(0, abandonCount)
        assertFalse(controller.isOwner("p1"))
        assertTrue(controller.isOwner("p2"))
        assertEquals(1f, volumes["p2"]!!, 0.001f)

        // 3. Stale Ep 1 deactivation arriving AFTER Ep 2 activation must be a safe no-op
        controller.deactivate("p1", deferAbandon = true)
        assertEquals(0, abandonCount)
        assertTrue(controller.isOwner("p2"))

        // 4. Reverse Compose order: Ep 2 deactivates (deferred) BEFORE Ep 1 activates -> ZERO abandon, ZERO re-request!
        controller.deactivate("p2", deferAbandon = true)
        assertEquals(0, abandonCount)
        assertTrue(controller.activate("p1"))
        playWhenReady["p1"] = true
        assertEquals(1, cancelledDeferred)
        assertEquals(1, reqCount)
        assertEquals(0, abandonCount)
        assertTrue(controller.isOwner("p1"))

        // 5. Deferred abandon DOES fire when no new player arrives within the window
        controller.deactivate("p1", deferAbandon = true)
        assertEquals(0, abandonCount)
        val fired = pendingDeferred
        assertNotNull(fired)
        pendingDeferred = null
        fired!!.invoke()
        assertEquals(1, abandonCount)

        // 6. Immediate deactivate (explicit user pause / ON_STOP) abandons right away
        assertTrue(controller.activate("p2"))
        playWhenReady["p2"] = true
        assertEquals(2, reqCount)
        controller.deactivate("p2", deferAbandon = false)
        assertEquals(2, abandonCount)

        // 7. Re-activate -> stale AUDIO_FOCUS_LOSS from old requestGen MUST be ignored!
        assertTrue(controller.activate("p2"))
        playWhenReady["p2"] = true
        assertEquals(3, reqCount)
        assertNotNull(staleListener)
        staleListener!!.invoke(staleGen, AUDIO_FOCUS_LOSS)
        assertTrue("Stale focus loss must NOT pause new active owner", paused.isEmpty())
        assertTrue(controller.isOwner("p2"))

        // 8. External duck -> lowers Ep 2 volume multiplier; GAIN restores it without extra resume
        lastListener?.invoke(lastGen, AUDIO_FOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(AUDIO_DUCK_MULTIPLIER, controller.duckMultiplierFor("p2"), 0.001f)
        assertEquals(AUDIO_DUCK_MULTIPLIER, volumes["p2"]!!, 0.001f)
        lastListener?.invoke(lastGen, AUDIO_FOCUS_GAIN)
        assertEquals(1f, controller.duckMultiplierFor("p2"), 0.001f)
        assertEquals(1f, volumes["p2"]!!, 0.001f)
        assertTrue(resumed.isEmpty())

        // 9. External transient loss pauses Ep 2 and resumes automatically on GAIN
        lastListener?.invoke(lastGen, AUDIO_FOCUS_LOSS_TRANSIENT)
        assertEquals(listOf("p2"), paused)
        assertFalse(controller.isOwner("p2"))
        lastListener?.invoke(lastGen, AUDIO_FOCUS_GAIN)
        assertEquals(listOf("p2"), resumed)
        assertTrue(controller.isOwner("p2"))

        // 10. Permanent external loss pauses Ep 2 and does NOT auto-resume on later GAIN
        paused.clear()
        resumed.clear()
        lastListener?.invoke(lastGen, AUDIO_FOCUS_LOSS)
        assertEquals(listOf("p2"), paused)
        lastListener?.invoke(lastGen, AUDIO_FOCUS_GAIN)
        assertTrue(resumed.isEmpty())

        // 11. DELAYED focus request returns false initially, then auto-resumes on subsequent GAIN
        controller.clear()
        paused.clear()
        resumed.clear()
        nextResult = AudioFocusRequestResult.DELAYED
        assertFalse(controller.activate("p1"))
        assertFalse(controller.isOwner("p1"))
        lastListener?.invoke(lastGen, AUDIO_FOCUS_GAIN)
        assertEquals(listOf("p1"), resumed)
        assertTrue(controller.isOwner("p1"))

        // 12. FAILED focus request returns false cleanly and does NOT auto-resume on GAIN
        controller.clear()
        resumed.clear()
        nextResult = AudioFocusRequestResult.FAILED
        assertFalse(controller.activate("p1"))
        assertFalse(controller.isOwner("p1"))
        lastListener?.invoke(lastGen, AUDIO_FOCUS_GAIN)
        assertTrue(resumed.isEmpty())
    }

    @Test
    fun fullscreenVerticalZoneAndSwipeAction_handlesThreeZonesThresholdsAndBoundaries() {
        // 3-zone split when episode swipe is enabled
        assertEquals(FullscreenVerticalZone.LEFT_BRIGHTNESS, resolveFullscreenVerticalZone(0f, 1000f, true))
        assertEquals(FullscreenVerticalZone.LEFT_BRIGHTNESS, resolveFullscreenVerticalZone(299f, 1000f, true))
        assertEquals(FullscreenVerticalZone.CENTER_EPISODE, resolveFullscreenVerticalZone(300f, 1000f, true))
        assertEquals(FullscreenVerticalZone.CENTER_EPISODE, resolveFullscreenVerticalZone(500f, 1000f, true))
        assertEquals(FullscreenVerticalZone.CENTER_EPISODE, resolveFullscreenVerticalZone(700f, 1000f, true))
        assertEquals(FullscreenVerticalZone.RIGHT_VOLUME, resolveFullscreenVerticalZone(701f, 1000f, true))
        assertEquals(FullscreenVerticalZone.RIGHT_VOLUME, resolveFullscreenVerticalZone(1000f, 1000f, true))

        // Disabled fallback reverts to 50/50 brightness/volume split
        assertEquals(FullscreenVerticalZone.LEFT_BRIGHTNESS, resolveFullscreenVerticalZone(499f, 1000f, false))
        assertEquals(FullscreenVerticalZone.RIGHT_VOLUME, resolveFullscreenVerticalZone(501f, 1000f, false))

        // Tiny drag ignored
        assertEquals(FullscreenEpisodeSwipeAction.NONE, resolveFullscreenVerticalSwipeAction(5f, 80f, 20f, true, true))
        assertEquals(FullscreenEpisodeSwipeAction.NONE, resolveFullscreenVerticalSwipeAction(-10f, 80f, 20f, true, true))

        // Swipe up (negative dy) -> next episode; swipe down (positive dy) -> previous episode
        assertEquals(FullscreenEpisodeSwipeAction.PREVIEW_NEXT, resolveFullscreenVerticalSwipeAction(-40f, 80f, 20f, true, true))
        assertEquals(FullscreenEpisodeSwipeAction.COMMIT_NEXT, resolveFullscreenVerticalSwipeAction(-80f, 80f, 20f, true, true))
        assertEquals(FullscreenEpisodeSwipeAction.PREVIEW_PREV, resolveFullscreenVerticalSwipeAction(40f, 80f, 20f, true, true))
        assertEquals(FullscreenEpisodeSwipeAction.COMMIT_PREV, resolveFullscreenVerticalSwipeAction(90f, 80f, 20f, true, true))

        // Boundaries report first/last cleanly without committing
        assertEquals(FullscreenEpisodeSwipeAction.BOUNDARY_FIRST, resolveFullscreenVerticalSwipeAction(90f, 80f, 20f, canPrev = false, canNext = true))
        assertEquals(FullscreenEpisodeSwipeAction.BOUNDARY_LAST, resolveFullscreenVerticalSwipeAction(-90f, 80f, 20f, canPrev = true, canNext = false))
    }

    @Test
    fun liveStreamingCenc_parsesLiveMoovAndDecryptsMdatSamplesViaHttpRange() {
        Assume.assumeTrue("Set HG_LIVE_E2E=1 to run live CDN streaming CENC verification", System.getenv("HG_LIVE_E2E") == "1")
        val tmpDir = Files.createTempDirectory("live_cenc_stream").toFile()
        try {
            val http = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val api = HongguoApiClient(http, deviceIdentityFile = tmpDir.resolve("device_identity.json"))
            val (chosenVid, variant, key16) = runBlocking {
                val feed = api.fetchRecommendFeed("hot-drama", page = 1, forceRefresh = true)
                var chosen: Triple<String, PlayVariant, ByteArray>? = null
                for (item in feed.items.take(5)) {
                    val detail = api.fetchSeriesDetail(item.seriesId, anonymous = true)
                    val ep = detail.episodes.firstOrNull() ?: continue
                    val info = api.fetchEpisodePlayInfo(ep.vid, QualityPreference.P1080, seriesId = item.seriesId, isBackground = false)
                    val enc = info.variants.firstOrNull { !it.contentKeyHex.isNullOrBlank() }
                    if (enc != null) {
                        chosen = Triple(ep.vid, enc, ByteHelpers.hexToBytes(enc.contentKeyHex!!))
                        break
                    }
                }
                chosen ?: error("No live encrypted variant found in top 5 feed items")
            }

            class OkHttpRangeSource(val url: String, val ua: String, val ref: String) : RawRangeDataSource {
                var respBody: okhttp3.ResponseBody? = null
                var stream: InputStream? = null
                var bytesRead = 0L
                var openCount = 0

                override fun open(offset: Long, length: Long): Long {
                    close()
                    openCount++
                    val b = Request.Builder().url(url).get()
                    if (ua.isNotBlank()) b.header("User-Agent", ua)
                    if (ref.isNotBlank()) b.header("Referer", ref)
                    if (offset > 0L || length > 0L) {
                        val endSpec = if (length > 0L) (offset + length - 1L).toString() else ""
                        b.header("Range", "bytes=$offset-$endSpec")
                    }
                    val resp = http.newCall(b.build()).execute()
                    if (!resp.isSuccessful) {
                        val code = resp.code
                        resp.close()
                        throw IllegalStateException("HTTP $code")
                    }
                    respBody = resp.body
                    stream = respBody?.byteStream()
                    val cr = resp.header("Content-Range")
                    if (cr != null && cr.startsWith("bytes ")) {
                        val slash = cr.indexOf('/')
                        if (slash > 6) {
                            val total = cr.substring(slash + 1).trim().toLongOrNull()
                            val rangePart = cr.substring(6, slash).split('-')
                            val start = rangePart.getOrNull(0)?.toLongOrNull() ?: offset
                            val end = rangePart.getOrNull(1)?.toLongOrNull()
                            if (end != null) return (end - start + 1L)
                            if (total != null) return (total - start)
                        }
                    }
                    return respBody?.contentLength() ?: -1L
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val s = stream ?: return -1
                    val n = s.read(buffer, offset, length)
                    if (n > 0) bytesRead += n.toLong()
                    return n
                }

                override fun close() {
                    runCatching { stream?.close() }
                    runCatching { respBody?.close() }
                    stream = null
                    respBody = null
                }
            }

            val raw = OkHttpRangeSource(variant.url, variant.userAgent, variant.referer)
            val planCache = CencPlanCache()
            val engine = CencStreamEngine("live_${chosenVid}", key16, planCache, raw)
            val t0 = System.nanoTime()
            val totalLen = engine.open(0L, -1L)
            val openMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("Expected >1MB live file, got $totalLen", totalLen > 1_000_000L)
            val plan = planCache.get("live_${chosenVid}")!!
            assertTrue("Streaming open must not read full file (read=${raw.bytesRead}, total=$totalLen)", raw.bytesRead < totalLen / 3)
            assertTrue("Encrypted spans must exist", plan.sampleOffsets.isNotEmpty())

            // Read decrypted header (ftyp + moovPatch) cleanly without closing raw open
            val headLen = (plan.moovEnd + 1024L).coerceAtMost(totalLen).toInt()
            val headBytes = ByteArray(headLen)
            var got = 0
            while (got < headLen) {
                val n = engine.read(headBytes, got, headLen - got)
                assertTrue(n > 0)
                got += n
            }
            engine.close()

            val moovSlice = headBytes.copyOfRange(plan.moovOff.toInt(), plan.moovEnd.toInt())
            val moovStr = String(moovSlice, StandardCharsets.ISO_8859_1)
            assertFalse("Decrypted streaming moov must have zero encv", moovStr.contains("encv"))
            assertFalse("Decrypted streaming moov must have zero enca", moovStr.contains("enca"))

            // Verify first encrypted sample decrypted via seek matches manual AES-CTR decrypt of raw bytes
            val s0Off = plan.sampleOffsets[0]
            val s0Len = minOf(plan.sampleLengths[0], 4096)
            val rawEncrypted = ByteArray(s0Len)
            OkHttpRangeSource(variant.url, variant.userAgent, variant.referer).also { direct ->
                direct.open(s0Off, s0Len.toLong())
                var d = 0
                while (d < s0Len) {
                    val n = direct.read(rawEncrypted, d, s0Len - d)
                    assertTrue(n > 0)
                    d += n
                }
                direct.close()
            }
            val expectedPlain = aesCtr(key16, plan.sampleIvs.copyOfRange(0, 16), rawEncrypted)
            val seekEngine = CencStreamEngine("live_${chosenVid}", key16, planCache, OkHttpRangeSource(variant.url, variant.userAgent, variant.referer))
            assertEquals(s0Len.toLong(), seekEngine.open(s0Off, s0Len.toLong()))
            val streamedSample = ByteArray(s0Len)
            var sg = 0
            while (sg < s0Len) {
                val n = seekEngine.read(streamedSample, sg, s0Len - sg)
                assertTrue(n > 0)
                sg += n
            }
            seekEngine.close()
            assertArrayEquals("Live CDN sample decryption mismatch!", expectedPlain, streamedSample)
            println("LIVE_STREAM_CENC_PASS openMs=$openMs openReadsBytes=${raw.bytesRead} totalLen=$totalLen spans=${plan.sampleOffsets.size}")
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
