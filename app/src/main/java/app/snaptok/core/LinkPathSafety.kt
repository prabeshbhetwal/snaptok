package app.snaptok.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.text.Normalizer

// Separator lookalikes with no NFKC mapping to '.', '/' or '\\'; NFKC equivalents are checked separately.
private val lookalikeSeparators = setOf('\u3002', '\u2044', '\u2215', '\u29F8', '\uFF61')

/**
 * True when a raw URL path could escape its route: traversal, backslashes, control or format
 * characters, malformed or non-UTF-8 escapes, or encoded '.', '/', '\\' or '%'.
 */
internal fun isUnsafeLinkPath(path: String): Boolean {
    if ('\\' in path || ".." in path) return true
    val decoded = decodePathStrictly(path) ?: return true
    if (decoded.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() || it in lookalikeSeparators }) {
        return true
    }
    if (decoded.any { it.code > 0x7F && foldsToSeparator(it) }) return true
    return path.split('/').any { segment ->
        val cleaned = segment.removePrefix("@")
        cleaned.isNotEmpty() && cleaned.all { it == '.' }
    }
}

private fun decodePathStrictly(path: String): String? = runCatching {
    val bytes = ByteArrayOutputStream(path.length)
    val plain = StringBuilder()
    fun flush() {
        if (plain.isEmpty()) return
        val encoded = UTF_8.newEncoder().encode(CharBuffer.wrap(plain))
        bytes.write(encoded.array(), encoded.arrayOffset() + encoded.position(), encoded.remaining())
        plain.setLength(0)
    }
    var index = 0
    while (index < path.length) {
        if (path[index] != '%') {
            plain.append(path[index++])
            continue
        }
        flush()
        require(index + 2 < path.length)
        val hi = Character.digit(path[index + 1], 16)
        val lo = Character.digit(path[index + 2], 16)
        require(hi >= 0 && lo >= 0)
        val byte = (hi shl 4) or lo
        require(byte != 0x2E && byte != 0x2F && byte != 0x5C && byte != 0x25)
        bytes.write(byte)
        index += 3
    }
    flush()
    UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
}.getOrNull()

private fun foldsToSeparator(char: Char): Boolean =
    Normalizer.normalize(char.toString(), Normalizer.Form.NFKC).any { it == '.' || it == '/' || it == '\\' }

/**
 * For a path that passed [isUnsafeLinkPath]: decodes escaped unreserved characters (letters,
 * digits, '-', '_', '~') and upper-cases the hex of the rest, so equivalent spellings share one route
 * and one dedup key.
 */
internal fun normalizeUnreservedEscapes(path: String): String {
    if ('%' !in path) return path
    val out = StringBuilder(path.length)
    var index = 0
    while (index < path.length) {
        if (path[index] == '%' && index + 2 < path.length) {
            val byte = path.substring(index + 1, index + 3).toInt(16)
            val char = byte.toChar()
            if (byte < 0x80 && (char.isLetterOrDigit() || char == '-' || char == '_' || char == '~')) out.append(char)
            else out.append('%').append(path.substring(index + 1, index + 3).uppercase())
            index += 3
        } else {
            out.append(path[index++])
        }
    }
    return out.toString()
}
