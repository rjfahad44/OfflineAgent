package com.fahad.offlineagent.data

import com.google.ai.edge.litertlm.ModelInfo
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * Context-window bounds for the active model file.
 *
 * [min]/[max] are token counts; [adjustable] is false when the engine fixes the
 * context size (e.g. a LiteRT-LM model without dynamic context).
 */
data class ModelLimits(
    val min: Int,
    val max: Int,
    val step: Int,
    val adjustable: Boolean,
) {
    fun clamp(value: Int): Int = value.coerceIn(min, max)

    /** Snaps a slider value to the configured step inside [min]..[max]. */
    fun snap(value: Int): Int {
        val clamped = clamp(value)
        if (step <= 0) return clamped
        val snapped = min + ((clamped - min + step / 2) / step) * step
        return snapped.coerceIn(min, max)
    }

    companion object {
        const val DEFAULT_CONTEXT = 4096
        const val MIN_CONTEXT = 1024
        const val MAX_CONTEXT_CAP = 32768
        const val CONTEXT_STEP = 256

        /** Safe starting point before the real model limits have been read. */
        val Default = ModelLimits(MIN_CONTEXT, DEFAULT_CONTEXT, CONTEXT_STEP, adjustable = true)

        private val FixedDefault = ModelLimits(DEFAULT_CONTEXT, DEFAULT_CONTEXT, CONTEXT_STEP, adjustable = false)

        private data class CacheKey(val path: String, val length: Long, val modified: Long)
        private val cache = ConcurrentHashMap<CacheKey, ModelLimits>()

        fun forFile(format: ModelFormat, file: File): ModelLimits {
            if (!file.exists() || file.length() <= 0L) return Default
            val key = CacheKey(file.absolutePath, file.length(), file.lastModified())
            cache[key]?.let { return it }
            val limits = when (format) {
                ModelFormat.Gguf -> ggufLimits(file)
                ModelFormat.LiteRtLm -> liteRtLimits(file)
            }
            if (cache.size > 8) cache.clear()
            cache[key] = limits
            return limits
        }

        private fun ggufLimits(file: File): ModelLimits {
            val contextLength = runCatching { readGgufContextLength(file) }.getOrNull()
                ?: return FixedDefault
            if (contextLength <= 0) return FixedDefault
            val high = contextLength.coerceIn(MIN_CONTEXT, MAX_CONTEXT_CAP)
            if (high <= MIN_CONTEXT) return ModelLimits(high, high, CONTEXT_STEP, adjustable = false)
            return ModelLimits(MIN_CONTEXT, high, CONTEXT_STEP, adjustable = true)
        }

        private fun liteRtLimits(file: File): ModelLimits {
            val info = runCatching { ModelInfo.from(file.absolutePath) }.getOrNull() ?: return FixedDefault
            return try {
                val max = info.maxContextTokens()
                when {
                    max <= 0 -> FixedDefault
                    info.isDynamicContext() -> {
                        val high = max.coerceIn(MIN_CONTEXT, MAX_CONTEXT_CAP)
                        if (high <= MIN_CONTEXT) ModelLimits(high, high, CONTEXT_STEP, adjustable = false)
                        else ModelLimits(MIN_CONTEXT, high, CONTEXT_STEP, adjustable = true)
                    }
                    else -> ModelLimits(max, max, CONTEXT_STEP, adjustable = false)
                }
            } catch (t: Throwable) {
                FixedDefault
            } finally {
                runCatching { info.close() }
            }
        }

        // ---- GGUF header parsing (metadata only) -------------------------

        private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian
        private const val MAX_STRING_BYTES = 1 shl 20

        private fun readGgufContextLength(file: File): Int? {
            BufferedInputStream(file.inputStream(), 1 shl 16).use { input ->
                if (readU32(input) != GGUF_MAGIC) return null
                val version = readU32(input)
                if (version == 0) return null
                skipFully(input, 8L) // tensor_count (u64)
                val kvCount = readU64(input)
                if (kvCount < 0 || kvCount > 1_000_000L) return null

                var arch: String? = null
                var contextLength: Long? = null
                var i = 0L
                while (i < kvCount) {
                    val key = readString(input)
                    val type = readU32(input)
                    when {
                        key == "general.architecture" -> {
                            arch = if (type == TYPE_STRING) readString(input) else {
                                skipValue(type, input)
                                null
                            }
                        }
                        arch != null && key == "$arch.context_length" -> {
                            contextLength = readIntegerValue(type, input)
                        }
                        else -> skipValue(type, input)
                    }
                    if (arch != null && contextLength != null) break
                    i++
                }
                val length = contextLength ?: return null
                return length.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
            }
        }

        private const val TYPE_UINT8 = 0
        private const val TYPE_INT8 = 1
        private const val TYPE_UINT16 = 2
        private const val TYPE_INT16 = 3
        private const val TYPE_UINT32 = 4
        private const val TYPE_INT32 = 5
        private const val TYPE_FLOAT32 = 6
        private const val TYPE_BOOL = 7
        private const val TYPE_STRING = 8
        private const val TYPE_ARRAY = 9
        private const val TYPE_UINT64 = 10
        private const val TYPE_INT64 = 11
        private const val TYPE_FLOAT64 = 12

        private fun elementSize(type: Int): Long = when (type) {
            TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> 1L
            TYPE_UINT16, TYPE_INT16 -> 2L
            TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> 4L
            TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> 8L
            else -> error("Unknown GGUF value type $type")
        }

        private fun skipValue(type: Int, input: InputStream) {
            when (type) {
                TYPE_STRING -> {
                    val len = readU64(input)
                    if (len < 0) error("Invalid GGUF string length")
                    skipFully(input, len)
                }
                TYPE_ARRAY -> {
                    val elemType = readU32(input)
                    val count = readU64(input)
                    if (count < 0) error("Invalid GGUF array length")
                    if (elemType == TYPE_STRING || elemType == TYPE_ARRAY) {
                        if (count > MAX_STRING_BYTES) error("GGUF array too large")
                        var i = 0L
                        while (i < count) {
                            skipValue(elemType, input)
                            i++
                        }
                    } else {
                        val size = elementSize(elemType)
                        if (count > Long.MAX_VALUE / size) error("Invalid GGUF array length")
                        skipFully(input, count * size)
                    }
                }
                else -> skipFully(input, elementSize(type))
            }
        }

        private fun readIntegerValue(type: Int, input: InputStream): Long? = when (type) {
            TYPE_UINT8 -> readByteOrThrow(input).toLong() and 0xFFL
            TYPE_INT8 -> readByteOrThrow(input).toByte().toLong()
            TYPE_UINT16 -> readU16(input).toLong() and 0xFFFFL
            TYPE_INT16 -> readU16(input).toShort().toLong()
            TYPE_UINT32 -> readU32(input).toLong() and 0xFFFFFFFFL
            TYPE_INT32 -> readU32(input).toLong()
            TYPE_UINT64 -> {
                val v = readU64(input)
                if (v < 0) null else v
            }
            TYPE_INT64 -> readU64(input)
            else -> {
                skipValue(type, input)
                null
            }
        }

        private fun readByteOrThrow(input: InputStream): Int {
            val b = input.read()
            if (b < 0) throw EOFException("Unexpected end of GGUF file")
            return b
        }

        private fun readFully(input: InputStream, buf: ByteArray) {
            var read = 0
            while (read < buf.size) {
                val n = input.read(buf, read, buf.size - read)
                if (n < 0) throw EOFException("Unexpected end of GGUF file")
                read += n
            }
        }

        private fun readU16(input: InputStream): Int =
            readByteOrThrow(input) or (readByteOrThrow(input) shl 8)

        private fun readU32(input: InputStream): Int =
            readByteOrThrow(input) or
                (readByteOrThrow(input) shl 8) or
                (readByteOrThrow(input) shl 16) or
                (readByteOrThrow(input) shl 24)

        private fun readU64(input: InputStream): Long {
            var v = 0L
            for (shift in 0 until 64 step 8) {
                v = v or (readByteOrThrow(input).toLong() shl shift)
            }
            return v
        }

        private fun readString(input: InputStream): String {
            val len = readU64(input)
            if (len < 0 || len > MAX_STRING_BYTES) error("Invalid GGUF string length")
            val bytes = ByteArray(len.toInt())
            readFully(input, bytes)
            return String(bytes, StandardCharsets.UTF_8)
        }

        private fun skipFully(input: InputStream, count: Long) {
            var remaining = count
            val scratch = ByteArray(1 shl 12)
            while (remaining > 0) {
                val n = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
                if (n < 0) throw EOFException("Unexpected end of GGUF file")
                remaining -= n
            }
        }
    }
}
