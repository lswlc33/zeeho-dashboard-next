package io.github.lswlc33.zeehoshared

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Synthetic fixtures only; shared by JVM and both iOS targets without a JVM cipher dependency. */
class ChallengeCryptoTest {
    @Test fun knownAes128192256VectorsIncludePkcs7Block() {
        // FIPS-197 Appendix C plaintext/key examples, followed by a full PKCS7 padding block.
        // Frozen expected ECB ciphertext was independently checked with Node/OpenSSL.
        val plain = hex("00112233445566778899aabbccddeeff")
        val vectors = listOf(
            "000102030405060708090a0b0c0d0e0f" to
                "69c4e0d86a7b0430d8cdb78070b4c55a954f64f2e4e86e9eee82d20216684899",
            "000102030405060708090a0b0c0d0e0f1011121314151617" to
                "dda97ca4864cdfe06eaf70a0ec0d71913fe7286abde5f03943d5777020259626",
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f" to
                "8ea2b7ca516745bfeafc49904b4960899f3b7504926f8bd36e3118e903a4cd4a"
        )
        vectors.forEach { (key, cipher) ->
            assertContentEquals(plain, platformDecryptChallenge(hex(cipher), hex(key)), "AES-${key.length * 4}")
        }
    }

    @Test fun pkcs7OutputLengthsAcrossBlockBoundaries() {
        // Each frozen block encrypts synthetic ASCII A bytes or the indicated PKCS7 tail.
        val vectors = listOf(
            0 to PADDING_BLOCK,
            1 to ONE_BYTE_BLOCK,
            15 to FIFTEEN_BYTE_BLOCK,
            16 to A_BLOCK + PADDING_BLOCK,
            17 to A_BLOCK + ONE_BYTE_BLOCK,
            31 to A_BLOCK + FIFTEEN_BYTE_BLOCK,
            32 to A_BLOCK.repeat(2) + PADDING_BLOCK,
            127 to A_BLOCK.repeat(7) + FIFTEEN_BYTE_BLOCK,
            128 to A_BLOCK.repeat(8) + PADDING_BLOCK
        )
        vectors.forEach { (length, cipher) ->
            val plain = platformDecryptChallenge(hex(cipher), KEY.encodeToByteArray())
            assertEquals(length, plain.size, "plaintext length $length")
            assertContentEquals(ByteArray(length) { 0x41 }, plain)
        }
    }

    @Test fun plaintextSuffixIsNeverUnpaddedTwice() {
        val vectors = listOf(
            "4101" to "2f996796122e96c8e0e0a5a80cf4090e",
            "410202" to "6da0146dab78b99eaddce3a919ee3722",
            "41030303" to "38113736dfa9aeb323709d3c3bd17f25",
            "10".repeat(16) to PADDING_BLOCK.repeat(2),
            "4100" to "dcd5ab3265a7debb34f1d037e93ad9ed"
        )
        vectors.forEach { (plain, cipher) ->
            assertContentEquals(hex(plain), platformDecryptChallenge(hex(cipher), KEY.encodeToByteArray()))
        }
    }

    @Test fun challengeEnvelopeUsesExactPlaintextForEveryKeySize() {
        val plain = "offline-challenge-123".encodeToByteArray()
        val vectors = listOf(
            KEY to "07c43a2dec02e7496234a961e7cba2deda3dd60c6aa0647c2a47252b75b253af",
            "0123456789abcdefghijklmn" to "071c437deb143e38a39a413e9dae52e7931247d435e537d455f904a7a97046e2",
            "0123456789abcdefghijklmnopqrstuv" to "f10812b3b6540b25f9a3d7cb495e8d5ed1886283862a5e44aa122d277474ddc6"
        )
        vectors.forEach { (key, cipher) ->
            assertContentEquals(byteArrayOf(0x0a, plain.size.toByte()) + plain, InductiveKeyCodec.challenge(hex(cipher), key))
        }
        val longest = ByteArray(127) { 0x41 }
        assertContentEquals(byteArrayOf(0x0a, 127) + longest,
            InductiveKeyCodec.challenge(hex(A_BLOCK.repeat(7) + FIFTEEN_BYTE_BLOCK), KEY))
    }

    @Test fun malformedPkcs7IsRejectedWithoutReturningPartialPlaintext() {
        // Raw AES-ECB blocks decrypt to an illegal zero pad, inconsistent 02/03, or oversized 11.
        val invalidLastBlocks = listOf(
            "0b9b15da4b44a0f5151dcfc4c01f35d5",
            "669b4ec644469487018eb7e197769912",
            "3c6abcf0190c52155189a1a9d9f3a453"
        )
        invalidLastBlocks.forEach { block ->
            listOf(block, A_BLOCK + block).forEach { cipher ->
                assertEquals("challenge_decryption", assertFailsWith<IllegalArgumentException> {
                    platformDecryptChallenge(hex(cipher), KEY.encodeToByteArray())
                }.message)
                assertChallengeRejected("challenge_decryption", hex(cipher))
            }
        }
    }

    @Test fun wrongKeyIsRejectedAndDoesNotPoisonNextDecryption() {
        assertEquals("challenge_decryption", assertFailsWith<IllegalArgumentException> {
            platformDecryptChallenge(hex(ONE_BYTE_BLOCK), "fedcba9876543210".encodeToByteArray())
        }.message)
        assertContentEquals(byteArrayOf(0x41), platformDecryptChallenge(hex(ONE_BYTE_BLOCK), KEY.encodeToByteArray()))
    }

    @Test fun invalidKeySizesAreRejectedBeforeNativePointerAccess() {
        listOf(0, 1, 15, 17, 23, 25, 31, 33).forEach { length ->
            assertFailsWith<IllegalArgumentException> {
                platformDecryptChallenge(hex(ONE_BYTE_BLOCK), ByteArray(length) { 0x41 })
            }
            assertChallengeRejected("material_encoding", hex(ONE_BYTE_BLOCK), "A".repeat(length))
        }
    }

    @Test fun emptyUnalignedAndOversizedChallengesAreRejected() {
        listOf(0, 1, 15, 17, 31, 129, 144).forEach { length ->
            assertChallengeRejected("challenge_size", ByteArray(length))
        }
        listOf(1, 15, 17, 31).forEach { length ->
            assertEquals("challenge_decryption", assertFailsWith<IllegalArgumentException> {
                platformDecryptChallenge(ByteArray(length), KEY.encodeToByteArray())
            }.message)
        }
        // 128 plaintext bytes require 144 ciphertext bytes and exceed the public challenge limit.
        assertChallengeRejected("challenge_size", hex(A_BLOCK.repeat(8) + PADDING_BLOCK))
    }

    @Test fun validPaddingDoesNotMakeInvalidChallengeTextAcceptable() {
        listOf(
            PADDING_BLOCK, // empty plaintext
            "2f996796122e96c8e0e0a5a80cf4090e", // A followed by 01
            "dcd5ab3265a7debb34f1d037e93ad9ed", // A followed by NUL
            "cb54e347e944f02eba71bf32b5078983" // lone UTF-8 continuation byte 80
        ).forEach { assertChallengeRejected("challenge_plaintext", hex(it)) }
    }

    @Test fun decryptionLeavesCallerInputsIntactAndReturnsIndependentBytes() {
        val cipher = hex(A_BLOCK + ONE_BYTE_BLOCK)
        val key = KEY.encodeToByteArray()
        val cipherBefore = cipher.copyOf()
        val keyBefore = key.copyOf()
        val first = platformDecryptChallenge(cipher, key)
        assertContentEquals(ByteArray(17) { 0x41 }, first)
        first.fill(0)
        assertContentEquals(ByteArray(17) { 0x41 }, platformDecryptChallenge(cipher, key))
        assertContentEquals(cipherBefore, cipher)
        assertContentEquals(keyBefore, key)
        val invalid = hex(A_BLOCK + "669b4ec644469487018eb7e197769912")
        val invalidBefore = invalid.copyOf()
        assertFailsWith<IllegalArgumentException> { platformDecryptChallenge(invalid, key) }
        assertContentEquals(invalidBefore, invalid)
        assertContentEquals(keyBefore, key)
    }

    private fun assertChallengeRejected(reason: String, encrypted: ByteArray, key: String = KEY) {
        assertEquals(reason, assertFailsWith<IllegalArgumentException> {
            InductiveKeyCodec.challenge(encrypted, key)
        }.message)
    }

    private fun hex(value: String): ByteArray {
        require(value.length % 2 == 0)
        return ByteArray(value.length / 2) { index -> value.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }

    private companion object {
        const val KEY = "0123456789abcdef"
        const val A_BLOCK = "3bfd04cc0d7ed55358e2cbe19de21383"
        const val PADDING_BLOCK = "377222e061a924c591cd9c27ea163ed4"
        const val ONE_BYTE_BLOCK = "8360e9944afedd0ebf2d1e868a860f4e"
        const val FIFTEEN_BYTE_BLOCK = "8c22b46ae5492fada678b79e2bdbd0eb"
    }
}
