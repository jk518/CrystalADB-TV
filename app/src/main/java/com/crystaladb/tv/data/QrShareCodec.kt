package com.crystaladb.tv.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Compact, self-contained QR share payload for custom IR code bundles.
 * Uses zlib + URL-safe Base64 so multi-key code sets fit inside QR capacity.
 *
 * Pure-Kotlin URL-safe Base64 (instead of java.util.Base64 which requires API 26)
 * so QR sharing works on Android 6.0 (API 23) and 7.x without crashing, while
 * staying byte-for-byte identical to Base64.getUrlEncoder().withoutPadding().
 */
object QrShareCodec {
    private const val PREFIX = "CADB1:"
    private val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray()
    private val DECODE_MAP = IntArray(128) { -1 }.also { arr ->
        for (i in ALPHABET.indices) arr[ALPHABET[i].code] = i
        arr['+'.code] = 62
        arr['/'.code] = 63
    }

    internal fun encodeUrlSafeNoPad(data: ByteArray): String {
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            sb.append(ALPHABET[b0 ushr 2])
            val rem = data.size - i
            if (rem > 1) {
                val b1 = data[i + 1].toInt() and 0xFF
                sb.append(ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                if (rem > 2) {
                    val b2 = data[i + 2].toInt() and 0xFF
                    sb.append(ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
                    sb.append(ALPHABET[b2 and 0x3F])
                } else {
                    sb.append(ALPHABET[(b1 and 0x0F) shl 2])
                }
            } else {
                sb.append(ALPHABET[(b0 and 0x03) shl 4])
            }
            i += 3
        }
        return sb.toString()
    }

    internal fun decodeUrlSafe(b64: String): ByteArray {
        val clean = StringBuilder(b64.length)
        for (ch in b64) {
            if (ch == '=' || ch.isWhitespace()) continue
            clean.append(ch)
        }
        if (clean.length % 4 == 1) throw IllegalArgumentException("无效的 Base64 长度")
        val out = ByteArrayOutputStream(clean.length * 3 / 4 + 2)
        var i = 0
        fun valAt(idx: Int): Int {
            val c = clean[idx].code
            val v = if (c < 128) DECODE_MAP[c] else -1
            if (v < 0) throw IllegalArgumentException("无效的 Base64 字符")
            return v
        }
        while (i + 4 <= clean.length) {
            val v0 = valAt(i); val v1 = valAt(i + 1); val v2 = valAt(i + 2); val v3 = valAt(i + 3)
            out.write((v0 shl 2) or (v1 ushr 4))
            out.write(((v1 and 0x0F) shl 4) or (v2 ushr 2))
            out.write(((v2 and 0x03) shl 6) or v3)
            i += 4
        }
        val left = clean.length - i
        if (left == 2) {
            val v0 = valAt(i); val v1 = valAt(i + 1)
            out.write((v0 shl 2) or (v1 ushr 4))
        } else if (left == 3) {
            val v0 = valAt(i); val v1 = valAt(i + 1); val v2 = valAt(i + 2)
            out.write((v0 shl 2) or (v1 ushr 4))
            out.write(((v1 and 0x0F) shl 4) or (v2 ushr 2))
        }
        return out.toByteArray()
    }

    fun compressText(text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val bos = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        deflater.setInput(bytes)
        deflater.finish()
        val buf = ByteArray(4096)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            bos.write(buf, 0, n)
        }
        deflater.end()
        return PREFIX + encodeUrlSafeNoPad(bos.toByteArray())
    }

    fun decompressText(payload: String): String {
        val p = payload.trim()
        val raw: ByteArray = if (p.startsWith(PREFIX)) {
            val b64 = p.removePrefix(PREFIX)
            val compressed = decodeUrlSafe(b64)
            val inflater = Inflater()
            inflater.setInput(compressed)
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            try {
                while (!inflater.finished()) {
                    val n = inflater.inflate(buf)
                    if (n == 0 && inflater.needsInput()) break
                    bos.write(buf, 0, n)
                }
            } finally {
                inflater.end()
            }
            bos.toByteArray()
        } else {
            p.toByteArray(Charsets.UTF_8)
        }
        return String(raw, Charsets.UTF_8)
    }
}
