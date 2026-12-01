package com.fc.safe.desktop.backup

import java.io.InputStream

/**
 * Shims for FC-AJDK-only helpers that never made it back to FC-JDK.
 * See migration plan §2.2 and §5. Drop these once FC-JDK exposes them.
 *
 * - [readOneJsonFromInputStream] — port of Android's brace-counter JSON
 *   splitter that lets us walk a concatenated backup blob one object at
 *   a time. FC-JDK has only `readOneJsonFromFile(FileInputStream)`.
 * - [makeJsonListString] — joins JSON objects with `\n\n` (matches
 *   Android's wire format).
 */
internal object BackupCodec {

    /**
     * Reads the next balanced `{…}` JSON object from [input]. Mirrors
     * Android's `JsonUtils.readOneJsonFromInputStream` brace counter:
     * every byte is appended to the buffer; `\` is passed through
     * without affecting depth so escape sequences inside strings do
     * not break counting. Returns null at EOF.
     */
    fun readOneJsonFromInputStream(input: InputStream): ByteArray? {
        val buf = java.io.ByteArrayOutputStream()
        var depth = 0
        var counting = false

        while (true) {
            val b = input.read()
            if (b < 0) return null
            val ch = b.toChar()

            if (ch == '\\') {
                buf.write(b)
                continue
            }

            if (ch == '{') {
                counting = true
                depth++
            } else if (ch == '}' && counting) {
                depth--
            }

            buf.write(b)

            if (counting && depth == 0) return buf.toByteArray()
        }
    }

    /** Joins JSONs with a blank-line separator, matching Android. */
    fun makeJsonListString(jsonList: List<String>): String =
        jsonList.joinToString("\n\n")

    /**
     * Every well-formed top-level `{…}` object in [text], in order,
     * skipping over damage instead of stopping at it.
     *
     * A backup scanned code by code arrives as the codes' text joined in
     * scan order. When a code is lost, the item it belonged to is cut
     * short; with a bare brace counter (Android's, and
     * [readOneJsonFromInputStream]) the cut item swallows the next
     * one — or every one after it. Here each candidate is scanned with
     * strings and escapes honoured and then parsed strictly; one that
     * fails is dropped and the scan restarts at the next `{`, which is
     * where the following item begins. So a missing code costs only its
     * own item, and whole items read in any order.
     *
     * Intact input gives the same objects as the brace counter, except
     * that a `{` or `}` inside a string no longer derails it.
     */
    fun splitJsonObjects(text: String): List<String> =
        objectRanges(text).map { text.substring(it) }

    /** Where each object [splitJsonObjects] returns sits in [text]. */
    private fun objectRanges(text: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        var from = 0
        while (true) {
            val start = text.indexOf('{', from)
            if (start < 0) break
            val end = matchingBrace(text, start)
            if (end >= 0 && isJsonObject(text.substring(start, end + 1))) {
                out += start..end
                from = end + 1
                continue
            }
            from = start + 1
        }
        return out
    }

    /**
     * The `items` a backup's [BackupHeader] declares, or null when the
     * text carries no header (a no-encrypt key export, a single pasted
     * key). Lets the import screens say "read 9 of 10" when codes are
     * missing.
     */
    fun declaredItems(text: String): Int? =
        splitJsonObjects(text).firstNotNullOfOrNull(::headerItems)

    /**
     * How far a backup being scanned code by code has got.
     *
     * [items] counts the complete objects that are entries — the header
     * and the password-hint object are not, matching what the header's
     * `items` counts. [partial] is true when text after the last complete
     * object opens another one: an item whose next part is still to scan.
     */
    data class ScanProgress(val items: Int, val declared: Int?, val partial: Boolean)

    fun scanProgress(text: String): ScanProgress {
        val ranges = objectRanges(text)
        var declared: Int? = null
        var items = 0
        for (r in ranges) {
            val json = text.substring(r)
            val h = headerItems(json)
            when {
                h != null -> if (declared == null) declared = h
                isBackupKey(json) -> Unit
                else -> items++
            }
        }
        val tailFrom = ranges.lastOrNull()?.let { it.last + 1 } ?: 0
        return ScanProgress(items, declared, text.indexOf('{', tailFrom) >= 0)
    }

    private fun headerItems(json: String): Int? =
        runCatching { gson.fromJson(json, BackupHeader::class.java) }.getOrNull()
            ?.takeIf { it.tClass != null && it.time != null }
            ?.items

    /** Only BackupKey's fields: `password`, `symkey`, `time`, `hint`. */
    private fun isBackupKey(json: String): Boolean = runCatching {
        val keys = gson.fromJson(json, com.google.gson.JsonObject::class.java).keySet()
        keys.isNotEmpty() && keys.all { it in BACKUP_KEY_FIELDS } && keys != setOf("time")
    }.getOrDefault(false)

    private val BACKUP_KEY_FIELDS = setOf("password", "symkey", "time", "hint")

    private val gson = com.google.gson.Gson()
    private val elementAdapter = gson.getAdapter(com.google.gson.JsonElement::class.java)

    /** Index of the `}` closing the object opened at [start], or -1. */
    private fun matchingBrace(text: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return -1
    }

    /** Strict parse: one JSON object and nothing after it. */
    private fun isJsonObject(candidate: String): Boolean = try {
        val reader = com.google.gson.stream.JsonReader(java.io.StringReader(candidate))
        reader.isLenient = false
        val element = elementAdapter.read(reader)
        element.isJsonObject && reader.peek() == com.google.gson.stream.JsonToken.END_DOCUMENT
    } catch (_: Exception) {
        false
    }
}

