// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import io.github.hongguo.mobile.core.CencPlanCache
import io.github.hongguo.mobile.core.CencStreamEngine
import io.github.hongguo.mobile.core.RawRangeDataSource

internal fun shouldRecoverMissingLength(remainingLength: Long, requestLength: Long): Boolean =
    remainingLength <= 0L && requestLength < 0L

@OptIn(UnstableApi::class)
internal class CacheRawRangeDataSource(
    private val uri: Uri,
    private val rawCacheKey: String,
    private val requestHeaders: Map<String, String> = emptyMap(),
    private val flags: Int = 0,
    private val upstreamFactory: DataSource.Factory,
    private val recoverMissingLength: ((offset: Long) -> Long)? = null
) : RawRangeDataSource {
    var activeDataSource: DataSource? = null
        private set

    override fun open(offset: Long, length: Long): Long {
        close()
        val underlying = upstreamFactory.createDataSource()
        activeDataSource = underlying
        val spec = DataSpec.Builder()
            .setUri(uri)
            .setKey(rawCacheKey)
            .setPosition(offset)
            .setLength(if (length < 0L) C.LENGTH_UNSET.toLong() else length)
            .setHttpRequestHeaders(requestHeaders)
            .setFlags(flags or DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
            .build()
        val rem = underlying.open(spec)
        val recover = recoverMissingLength
        if (shouldRecoverMissingLength(rem, length) && recover != null) {
            close()
            val recoveredTotal = runCatching { recover(offset) }.getOrDefault(-1L)
            if (recoveredTotal > 0L) {
                if (recoveredTotal <= offset) {
                    return 0L
                }
                val retryDs = upstreamFactory.createDataSource()
                activeDataSource = retryDs
                return retryDs.open(spec)
            }
            return rem
        }
        return rem
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val cur = activeDataSource ?: return C.RESULT_END_OF_INPUT
        return cur.read(buffer, offset, length)
    }

    override fun close() {
        val cur = activeDataSource
        activeDataSource = null
        if (cur != null) {
            runCatching { cur.close() }
        }
    }
}

@OptIn(UnstableApi::class)
class StreamingCencDataSource(
    private val rawCacheKey: String,
    private val key16: ByteArray,
    private val planCache: CencPlanCache,
    private val upstreamFactory: DataSource.Factory,
    private val recoverMissingLength: ((offset: Long) -> Long)? = null
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val rawCacheKey: String,
        private val key16: ByteArray,
        private val planCache: CencPlanCache,
        private val upstreamFactory: DataSource.Factory,
        private val recoverMissingLength: ((offset: Long) -> Long)? = null
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            StreamingCencDataSource(rawCacheKey, key16, planCache, upstreamFactory, recoverMissingLength)
    }

    private var activeDataSpec: DataSpec? = null
    private var rawAdapter: CacheRawRangeDataSource? = null
    private var engine: CencStreamEngine? = null
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        activeDataSpec = dataSpec
        transferInitializing(dataSpec)

        val adapter = CacheRawRangeDataSource(
            uri = dataSpec.uri,
            rawCacheKey = rawCacheKey,
            requestHeaders = dataSpec.httpRequestHeaders,
            flags = dataSpec.flags,
            upstreamFactory = upstreamFactory,
            recoverMissingLength = recoverMissingLength
        )
        rawAdapter = adapter

        val streamEngine = CencStreamEngine(
            cacheKey = rawCacheKey,
            key16 = key16,
            planCache = planCache,
            rawSource = adapter
        )
        engine = streamEngine
        return try {
            val reqLen = if (dataSpec.length == C.LENGTH_UNSET.toLong()) -1L else dataSpec.length
            val rem = streamEngine.open(dataSpec.position, reqLen)
            opened = true
            transferStarted(dataSpec)
            rem
        } catch (t: Throwable) {
            runCatching { streamEngine.close() }
            engine = null
            rawAdapter = null
            activeDataSpec = null
            throw t
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val curEngine = engine ?: return C.RESULT_END_OF_INPUT
        val read = curEngine.read(buffer, offset, length)
        if (read > 0) {
            bytesTransferred(read)
        }
        return if (read < 0) C.RESULT_END_OF_INPUT else read
    }

    override fun getUri(): Uri? = rawAdapter?.activeDataSource?.uri ?: activeDataSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        rawAdapter?.activeDataSource?.responseHeaders ?: emptyMap()

    override fun close() {
        runCatching { engine?.close() }
        engine = null
        rawAdapter = null
        activeDataSpec = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}
