package io.github.lswlc33.zeehowebnext

import java.security.MessageDigest

/** Only operation names and one-way fingerprints are persisted, never addresses or credentials. */
internal class CouiMallWriteJournal(
    private val read: (String) -> String? = { memory[it] },
    private val write: (String, String?) -> Boolean = { key, value ->
        if (value == null) memory.remove(key) else memory[key] = value
        true
    },
) {
    fun pending(owner: String, slot: String): String? = synchronized(lock) { read(key(owner, slot)) }
    fun begin(owner: String, slot: String, expected: String): Boolean = synchronized(lock) {
        if (listOf("order", "cart", "address").any { read(key(owner, it)) != null }) return@synchronized false
        write(key(owner, slot), expected)
    }
    fun clear(owner: String, slot: String): Boolean = synchronized(lock) { write(key(owner, slot), null) }
    private fun key(owner: String, slot: String) = "pending_" + digest(owner) + "_" + slot
    companion object {
        private val lock = Any()
        private val memory = HashMap<String, String>()
        val shared = CouiMallWriteJournal()
        fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
