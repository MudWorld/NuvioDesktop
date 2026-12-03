package com.nuvio.app.features.plugins

import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class AesGcmPureTest {
    private fun jvmAesEcbBlock(key: ByteArray): (ByteArray) -> ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        return { block -> cipher.doFinal(block) }
    }

    @Test
    fun matchesNistAes128GcmTestCase2() {
        // NIST SP 800-38D Test Case 2 (AES-128, 96-bit zero IV, 16-byte zero plaintext, no AAD)
        val key = ByteArray(16)
        val iv = ByteArray(12)
        val plaintext = ByteArray(16)

        val expectedCiphertext = pluginHexToByteArray("0388dace60b6a392f328c2b971b2fe78")
        val expectedTag = pluginHexToByteArray("ab6e47d42cec13bdf53a67b21257bddf")
        val expectedCombined = expectedCiphertext + expectedTag

        val encrypted = AesGcmPure.encrypt(iv, plaintext, jvmAesEcbBlock(key))
        assertContentEquals(expectedCombined, encrypted)

        val decrypted = AesGcmPure.decrypt(iv, encrypted, jvmAesEcbBlock(key))
        assertContentEquals(plaintext, decrypted)
    }

    @Test
    fun matchesNistAes256GcmTestCase14() {
        // NIST SP 800-38D Test Case 14 (AES-256, 96-bit zero IV, 16-byte zero plaintext, no AAD)
        val key = ByteArray(32)
        val iv = ByteArray(12)
        val plaintext = ByteArray(16)

        val expectedCiphertext = pluginHexToByteArray("cea7403d4d606b6e074ec5d3baf39d18")
        val expectedTag = pluginHexToByteArray("d0d1c8a799996bf0265b98b5d48ab919")
        val expectedCombined = expectedCiphertext + expectedTag

        val encrypted = AesGcmPure.encrypt(iv, plaintext, jvmAesEcbBlock(key))
        assertContentEquals(expectedCombined, encrypted)

        val decrypted = AesGcmPure.decrypt(iv, encrypted, jvmAesEcbBlock(key))
        assertContentEquals(plaintext, decrypted)
    }

    @Test
    fun interoperatesWithJvmAes256GcmAcrossPayloadSizesAndIvLengths() {
        val key = pluginHexToByteArray("00112233445566778899aabbccddeeff0123456789abcdef0123456789abcdef")
        val iv12 = pluginHexToByteArray("cafebabefacedbaddecaf888")
        val iv16 = pluginHexToByteArray("0102030405060708090a0b0c0d0e0f10")

        val payloads = listOf(
            ByteArray(0),
            "hello".encodeToByteArray(),
            "https://example.com/hls/master.m3u8?token=abc123&lang=en&exp=9999999999".encodeToByteArray(),
            ByteArray(1024) { (it * 31 + 7).toByte() },
        )

        for (iv in listOf(iv12, iv16)) {
            for (payload in payloads) {
                val jvmEncrypted = pluginAesEncrypt("AES-GCM", key, iv, payload)
                val pureEncrypted = AesGcmPure.encrypt(iv, payload, jvmAesEcbBlock(key))
                assertContentEquals(jvmEncrypted, pureEncrypted)

                val pureDecrypted = AesGcmPure.decrypt(iv, jvmEncrypted, jvmAesEcbBlock(key))
                assertContentEquals(payload, pureDecrypted)

                val jvmDecrypted = pluginAesDecrypt("AES-GCM", key, iv, pureEncrypted)
                assertContentEquals(payload, jvmDecrypted)
            }
        }
    }

    @Test
    fun rejectsTamperedCiphertextOrTag() {
        val key = ByteArray(32) { (it + 1).toByte() }
        val iv = ByteArray(12) { (it + 10).toByte() }
        val payload = "{\"sources\":[{\"url\":\"https://cdn.example/video.m3u8\"}]}".encodeToByteArray()

        val encrypted = AesGcmPure.encrypt(iv, payload, jvmAesEcbBlock(key))

        val tamperedTag = encrypted.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0x01).toByte() }
        assertFailsWith<IllegalStateException> {
            AesGcmPure.decrypt(iv, tamperedTag, jvmAesEcbBlock(key))
        }

        val tamperedBody = encrypted.copyOf().apply { this[0] = (this[0].toInt() xor 0x80).toByte() }
        assertFailsWith<IllegalStateException> {
            AesGcmPure.decrypt(iv, tamperedBody, jvmAesEcbBlock(key))
        }
    }
}
