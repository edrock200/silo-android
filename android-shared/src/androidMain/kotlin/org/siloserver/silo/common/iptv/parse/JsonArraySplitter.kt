package org.siloserver.silo.common.iptv.parse

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** An answer that is not the JSON it should be (an HTML page, or cut off). */
class IptvFormatException(message: String) : IOException(message)

/**
 * Splits a JSON answer into its top-level elements while the bytes arrive
 * (port of `json_array_splitter.dart`), so a list of hundreds of thousands of
 * rows is never held or decoded whole: each element is decoded alone.
 *
 * - `[a, b, …]` yields each element;
 * - `{"0": a, "1": b, …}` (rows keyed by index) yields each value;
 * - `null`, `{}`, `[]`, `false`, a number or a string yield nothing;
 * - anything else (an HTML page) throws [IptvFormatException], and so does an
 *   answer that ends inside the list ([close]).
 *
 * Works on UTF-8 bytes: structural characters are ASCII and every byte of a
 * multi-byte character is 0x80 or above, so a character split across chunks
 * is carried over with its element's bytes.
 */
class JsonArraySplitter(private val decode: (ByteArray) -> JsonElement = ::defaultDecode) {
    // Top level: 0 = not started, 1 = in the array, 2 = in the object, 3 = finished.
    private var top = 0
    private var bom = true

    private var expectKey = true
    private var inKey = false
    private var keyEscape = false

    private var element: ByteArrayOutputStream? = null
    private var depth = 0
    private var inString = false
    private var escape = false
    private var scalar = false

    /** Elements produced so far. */
    var count = 0
        private set

    val done: Boolean get() = top == 3

    /** Feed the next chunk ([offset], [length]); returns the elements it completed, in order. */
    fun add(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): List<JsonElement> {
        val out = ArrayList<JsonElement>()
        var i = offset
        val n = offset + length
        var mark = if (element == null) -1 else offset

        fun finish(endExclusive: Int) {
            val builder = element!!
            if (endExclusive > mark) builder.write(bytes, mark, endExclusive - mark)
            element = null
            mark = -1
            scalar = false
            out += decodeElement(builder.toByteArray())
            count++
        }

        while (i < n) {
            val b = bytes[i].toInt() and 0xff
            if (top == 3) break
            if (top == 0) {
                if (bom && i + 2 < n && b == 0xef && (bytes[i + 1].toInt() and 0xff) == 0xbb &&
                    (bytes[i + 2].toInt() and 0xff) == 0xbf
                ) {
                    i += 3
                    bom = false
                    continue
                }
                bom = false
                if (isSpace(b)) {
                    i++
                    continue
                }
                when {
                    b == LBRACKET -> top = 1
                    b == LBRACE -> {
                        top = 2
                        expectKey = true
                    }
                    b == QUOTE || b == 0x2d || b in 0x30..0x39 || b == 0x6e || b == 0x74 || b == 0x66 -> {
                        // A string, number, null, true or false: no rows.
                        top = 3
                        break
                    }
                    else -> throw IptvFormatException("the answer is not JSON")
                }
                i++
                continue
            }

            if (element != null) {
                if (scalar) {
                    if (isSpace(b) || b == COMMA || b == RBRACKET || b == RBRACE) {
                        finish(i)
                        continue // the delimiter is handled at the top level
                    }
                    i++
                    continue
                }
                if (inString) {
                    if (escape) {
                        escape = false
                    } else if (b == BACKSLASH) {
                        escape = true
                    } else if (b == QUOTE) {
                        inString = false
                        if (depth == 0) {
                            finish(i + 1)
                            i++
                            continue
                        }
                    }
                    i++
                    continue
                }
                if (b == QUOTE) {
                    inString = true
                } else if (b == LBRACE || b == LBRACKET) {
                    depth++
                } else if (b == RBRACE || b == RBRACKET) {
                    depth--
                    if (depth == 0) {
                        finish(i + 1)
                        i++
                        continue
                    }
                }
                i++
                continue
            }

            // Between elements.
            if (inKey) {
                if (keyEscape) keyEscape = false
                else if (b == BACKSLASH) keyEscape = true
                else if (b == QUOTE) inKey = false
                i++
                continue
            }
            if (isSpace(b) || b == COMMA) {
                i++
                continue
            }
            if ((top == 1 && b == RBRACKET) || (top == 2 && b == RBRACE)) {
                top = 3
                break
            }
            if (top == 2 && expectKey) {
                when (b) {
                    QUOTE -> inKey = true
                    COLON -> expectKey = false
                    else -> throw IptvFormatException("malformed object")
                }
                i++
                continue
            }
            if (top == 2 && b == COLON) {
                i++
                continue
            }
            // An element starts here.
            element = ByteArrayOutputStream(256)
            mark = i
            depth = 0
            inString = false
            escape = false
            scalar = false
            if (top == 2) expectKey = true
            when (b) {
                QUOTE -> inString = true
                LBRACE, LBRACKET -> depth = 1
                else -> scalar = true
            }
            i++
        }
        val pending = element
        if (pending != null && mark in offset until n) pending.write(bytes, mark, n - mark)
        return out
    }

    /** The answer ended: throws when it ended inside the list. */
    fun close() {
        if (top == 1 || top == 2) throw IptvFormatException("the answer ended early")
    }

    private fun decodeElement(bytes: ByteArray): JsonElement = try {
        decode(bytes)
    } catch (e: SerializationException) {
        throw IptvFormatException("an element is not JSON")
    } catch (e: IllegalArgumentException) {
        throw IptvFormatException("an element is not JSON")
    }

    private companion object {
        const val LBRACE = 0x7b
        const val RBRACE = 0x7d
        const val LBRACKET = 0x5b
        const val RBRACKET = 0x5d
        const val QUOTE = 0x22
        const val BACKSLASH = 0x5c
        const val COMMA = 0x2c
        const val COLON = 0x3a

        fun isSpace(b: Int) = b == 0x20 || b == 0x0a || b == 0x0d || b == 0x09

        fun defaultDecode(bytes: ByteArray): JsonElement = Json.parseToJsonElement(String(bytes, Charsets.UTF_8))
    }
}
