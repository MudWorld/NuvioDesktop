package com.nuvio.app.features.plugins

/**
 * Pure-Kotlin NIST SP 800-38D AES-GCM implementation parameterized by a single-block
 * AES-ECB encryption callback. Used on iOS so AES-GCM never calls Apple's private
 * CommonCrypto `CCCryptorCreateWithMode(kCCModeGCM)` SPI (which crashes with SIGSEGV
 * inside `ccClearCryptor` on iOS).
 */
internal object AesGcmPure {
    private const val BLOCK_SIZE = 16
    private const val TAG_SIZE = 16

    fun encrypt(
        iv: ByteArray,
        plaintext: ByteArray,
        encryptBlock: (ByteArray) -> ByteArray,
        aad: ByteArray = ByteArray(0),
    ): ByteArray {
        require(iv.isNotEmpty()) { "AES-GCM requires a non-empty IV" }
        val h = encryptBlock(ByteArray(BLOCK_SIZE))
        val j0 = computeJ0(h, iv)
        val initialCounter = j0.copyOf().also(::inc32)
        val ciphertext = gctr(initialCounter, plaintext, encryptBlock)
        val tag = computeTag(h, j0, aad, ciphertext, encryptBlock)
        return ciphertext + tag
    }

    fun decrypt(
        iv: ByteArray,
        ciphertextWithTag: ByteArray,
        encryptBlock: (ByteArray) -> ByteArray,
        aad: ByteArray = ByteArray(0),
    ): ByteArray {
        require(iv.isNotEmpty()) { "AES-GCM requires a non-empty IV" }
        require(ciphertextWithTag.size >= TAG_SIZE) { "Data too short for GCM decryption" }

        val ciphertextLen = ciphertextWithTag.size - TAG_SIZE
        val ciphertext = ciphertextWithTag.copyOfRange(0, ciphertextLen)
        val receivedTag = ciphertextWithTag.copyOfRange(ciphertextLen, ciphertextWithTag.size)

        val h = encryptBlock(ByteArray(BLOCK_SIZE))
        val j0 = computeJ0(h, iv)
        val expectedTag = computeTag(h, j0, aad, ciphertext, encryptBlock)

        var diff = 0
        for (i in 0 until TAG_SIZE) {
            diff = diff or (expectedTag[i].toInt() xor receivedTag[i].toInt())
        }
        if (diff != 0) {
            error("AES-GCM authentication tag verification failed")
        }

        val initialCounter = j0.copyOf().also(::inc32)
        return gctr(initialCounter, ciphertext, encryptBlock)
    }

    private fun computeJ0(h: ByteArray, iv: ByteArray): ByteArray {
        if (iv.size == 12) {
            val j0 = ByteArray(BLOCK_SIZE)
            iv.copyInto(j0, destinationOffset = 0, startIndex = 0, endIndex = 12)
            j0[15] = 1
            return j0
        }
        return ghash(h, aad = ByteArray(0), ciphertext = iv)
    }

    private fun computeTag(
        h: ByteArray,
        j0: ByteArray,
        aad: ByteArray,
        ciphertext: ByteArray,
        encryptBlock: (ByteArray) -> ByteArray,
    ): ByteArray {
        val s = ghash(h, aad, ciphertext)
        val eJ0 = encryptBlock(j0)
        val tag = ByteArray(TAG_SIZE)
        for (i in 0 until TAG_SIZE) {
            tag[i] = (s[i].toInt() xor eJ0[i].toInt()).toByte()
        }
        return tag
    }

    private fun gctr(
        initialCounter: ByteArray,
        input: ByteArray,
        encryptBlock: (ByteArray) -> ByteArray,
    ): ByteArray {
        if (input.isEmpty()) return ByteArray(0)
        val output = ByteArray(input.size)
        val counter = initialCounter.copyOf()
        var offset = 0
        while (offset < input.size) {
            val keystream = encryptBlock(counter)
            val blockLen = minOf(BLOCK_SIZE, input.size - offset)
            for (i in 0 until blockLen) {
                output[offset + i] = (input[offset + i].toInt() xor keystream[i].toInt()).toByte()
            }
            offset += blockLen
            if (offset < input.size) {
                inc32(counter)
            }
        }
        return output
    }

    private fun inc32(counter: ByteArray) {
        var carry = 1
        for (i in 15 downTo 12) {
            val sum = (counter[i].toInt() and 0xFF) + carry
            counter[i] = (sum and 0xFF).toByte()
            carry = sum ushr 8
            if (carry == 0) break
        }
    }

    private fun ghash(h: ByteArray, aad: ByteArray, ciphertext: ByteArray): ByteArray {
        var y = ByteArray(BLOCK_SIZE)
        y = ghashBlocks(y, h, aad)
        y = ghashBlocks(y, h, ciphertext)

        val lenBlock = ByteArray(BLOCK_SIZE)
        putLongBE(lenBlock, 0, aad.size.toLong() * 8L)
        putLongBE(lenBlock, 8, ciphertext.size.toLong() * 8L)
        xorInto(y, lenBlock, BLOCK_SIZE)
        return gf128Mul(y, h)
    }

    private fun ghashBlocks(initialY: ByteArray, h: ByteArray, data: ByteArray): ByteArray {
        var y = initialY
        var offset = 0
        val chunk = ByteArray(BLOCK_SIZE)
        while (offset < data.size) {
            val len = minOf(BLOCK_SIZE, data.size - offset)
            chunk.fill(0)
            data.copyInto(chunk, destinationOffset = 0, startIndex = offset, endIndex = offset + len)
            xorInto(y, chunk, BLOCK_SIZE)
            y = gf128Mul(y, h)
            offset += len
        }
        return y
    }

    private fun xorInto(target: ByteArray, source: ByteArray, length: Int) {
        for (i in 0 until length) {
            target[i] = (target[i].toInt() xor source[i].toInt()).toByte()
        }
    }

    private fun putLongBE(target: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 8) {
            target[offset + i] = ((value ushr (56 - i * 8)) and 0xFFL).toByte()
        }
    }

    private fun gf128Mul(x: ByteArray, y: ByteArray): ByteArray {
        val z = ByteArray(BLOCK_SIZE)
        val v = y.copyOf()
        for (bitIndex in 0 until 128) {
            val xBit = (x[bitIndex ushr 3].toInt() ushr (7 - (bitIndex and 7))) and 1
            if (xBit != 0) {
                for (b in 0 until BLOCK_SIZE) {
                    z[b] = (z[b].toInt() xor v[b].toInt()).toByte()
                }
            }
            val lsb = v[15].toInt() and 1
            for (b in 15 downTo 1) {
                v[b] = (((v[b].toInt() and 0xFF) ushr 1) or ((v[b - 1].toInt() and 1) shl 7)).toByte()
            }
            v[0] = ((v[0].toInt() and 0xFF) ushr 1).toByte()
            if (lsb != 0) {
                v[0] = (v[0].toInt() xor 0xE1).toByte()
            }
        }
        return z
    }
}
