package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Exact canonical plaintext order for platform AES/ECB/PKCS padding. No protocol key belongs here. */
public fun appUnlockPlaintext(vin: String, lockFlag: Int): String {
    if (!AppSnapshotCodec.validVin(vin) || lockFlag !in 0..1) fail("UNLOCK_PAYLOAD_INVALID")
    return buildJsonObject { put("lockFlag", lockFlag); put("vinNo", vin) }.toString()
}
