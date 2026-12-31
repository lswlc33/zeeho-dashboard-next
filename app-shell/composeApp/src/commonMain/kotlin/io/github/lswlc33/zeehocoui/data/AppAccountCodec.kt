package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*

/** Strict compatibility format: [{"token":"…","userid":"…"}], with duplicate keys rejected. */
public object AppAccountCodec {
    public const val MAX_ACCOUNTS: Int = 20
    public const val MAX_BYTES: Int = 1_048_576
    public data class Entry(val token: String, val userid: String) {
        override fun toString(): String = "Entry(redacted)"
    }

    public fun decode(text: String): List<Entry> {
        val root = StrictJson.parse(text, MAX_BYTES) as? JsonArray ?: fail("BACKUP_FIELDS")
        if (root.size !in 1..MAX_ACCOUNTS) fail("BACKUP_COUNT")
        val owners = mutableMapOf<String, String>()
        return root.map { value ->
            val row = value as? JsonObject ?: fail("BACKUP_FIELDS")
            if (row.keys != setOf("token", "userid")) fail("BACKUP_FIELDS")
            val rawToken = row.string("token", "BACKUP_FIELDS")
            if (rawToken.any { it == '\r' || it == '\n' || it == '\u0000' }) fail("BACKUP_TOKEN")
            val token = AppCredentials.cleanToken(rawToken)
            val uid = row.string("userid", "BACKUP_FIELDS")
            if (!AppCredentials.validToken(token)) fail("BACKUP_TOKEN")
            if (!AppCredentials.validUid(uid)) fail("BACKUP_USERID")
            val previous = owners.put(token, uid)
            if (previous != null && previous != uid) fail("BACKUP_TOKEN_OWNER_CONFLICT")
            Entry(token, uid)
        }.distinct()
    }

    public fun encode(accounts: List<AppAccount>): String {
        if (accounts.size !in 1..MAX_ACCOUNTS) fail("BACKUP_COUNT")
        val text = JsonArray(accounts.map { a -> buildJsonObject { put("token", a.token); put("userid", a.userid) } }).toString()
        decode(text)
        return text
    }
}

internal fun fail(code: String): Nothing = throw AppFailure(code)
internal fun JsonObject.string(key: String, code: String = "SNAPSHOT_FIELDS"): String {
    val p = this[key] as? JsonPrimitive ?: fail(code)
    if (!p.isString) fail(code)
    return p.content
}

/** kotlinx Json accepts duplicate object keys; scan/construct here to retain the existing strict contract. */
internal object StrictJson {
    fun parse(text: String, maxBytes: Int = 1_048_576): JsonElement {
        validateUnicode(text)
        if (text.length > maxBytes || text.encodeToByteArray().size > maxBytes) fail("JSON_SIZE")
        return Parser(text).parse()
    }

    private fun validateUnicode(text: String) {
        var i = 0
        while (i < text.length) {
            val ch = text[i++]
            if (ch.isHighSurrogate()) {
                if (i >= text.length || !text[i++].isLowSurrogate()) fail("JSON_UNICODE")
            } else if (ch.isLowSurrogate()) fail("JSON_UNICODE")
        }
    }

    private class Parser(val text: String) {
        var at = 0
        var nodes = 0
        fun space() { while (at < text.length && text[at] in " \t\r\n") at++ }
        fun take(c: Char): Boolean { space(); return if (at < text.length && text[at] == c) { at++; true } else false }
        fun need(c: Char) { if (!take(c)) fail("JSON_SYNTAX") }
        fun parse(): JsonElement { val result = value(0); space(); if (at != text.length) fail("JSON_SYNTAX"); return result }
        fun value(depth: Int): JsonElement {
            if (depth > 32 || ++nodes > 100_000) fail("JSON_SIZE")
            space()
            if (at >= text.length) fail("JSON_SYNTAX")
            if (text[at] == '"') return JsonPrimitive(string())
            if (take('{')) {
                val result = linkedMapOf<String, JsonElement>()
                if (take('}')) return JsonObject(result)
                while (true) {
                    val key = string(); need(':')
                    if (result.containsKey(key)) fail("JSON_DUPLICATE_KEY")
                    result[key] = value(depth + 1)
                    if (take('}')) return JsonObject(result)
                    need(',')
                }
            }
            if (take('[')) {
                val result = mutableListOf<JsonElement>()
                if (take(']')) return JsonArray(result)
                while (true) { result += value(depth + 1); if (take(']')) return JsonArray(result); need(',') }
            }
            // Avoid building a list of boxed literals for every number in history and telemetry.
            when (text[at]) {
                't' -> if (text.startsWith("true", at)) { at += 4; return JsonPrimitive(true) }
                'f' -> if (text.startsWith("false", at)) { at += 5; return JsonPrimitive(false) }
                'n' -> if (text.startsWith("null", at)) { at += 4; return JsonNull }
            }
            val start = at
            if (at < text.length && text[at] == '-') at++
            if (at >= text.length) fail("JSON_SYNTAX")
            if (text[at] == '0') at++ else {
                if (text[at] !in '1'..'9') fail("JSON_SYNTAX")
                digits()
            }
            if (at < text.length && text[at] == '.') { at++; val before = at; digits(); if (at == before) fail("JSON_SYNTAX") }
            if (at < text.length && text[at] in "eE") {
                at++; if (at < text.length && text[at] in "+-") at++
                val before = at; digits(); if (at == before) fail("JSON_SYNTAX")
            }
            return try { Json.parseToJsonElement(text.substring(start, at)) } catch (_: Exception) { fail("JSON_SYNTAX") }
        }
        fun digits() { while (at < text.length && text[at] in '0'..'9') at++ }
        fun string(): String {
            need('"')
            val result = StringBuilder()
            while (at < text.length) {
                var c = text[at++]
                if (c == '"') return result.toString().also(::validateUnicode)
                if (c.code < 32) fail("JSON_SYNTAX")
                if (c == '\\') {
                    if (at == text.length) fail("JSON_SYNTAX")
                    c = when (text[at++]) {
                        '"' -> '"'; '\\' -> '\\'; '/' -> '/'; 'b' -> '\b'; 'f' -> '\u000C'
                        'n' -> '\n'; 'r' -> '\r'; 't' -> '\t'
                        'u' -> {
                            if (at + 4 > text.length) fail("JSON_SYNTAX")
                            val n = text.substring(at, at + 4).toIntOrNull(16) ?: fail("JSON_SYNTAX")
                            at += 4; n.toChar()
                        }
                        else -> fail("JSON_SYNTAX")
                    }
                }
                result.append(c)
            }
            fail("JSON_SYNTAX")
        }
    }
}
