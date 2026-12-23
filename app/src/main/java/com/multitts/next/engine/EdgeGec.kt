package com.multitts.next.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Edge Read Aloud v2 uses a protocol-specific SHA-256 state and a little-endian CS64 prefix.
 * Parameters are described by the EdgeFreeTtsClient protocol reference in Orientalsilk/multitts-md3.
 */
internal object EdgeGec {
    const val CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    const val VERSION = "2-143.0.3650.75"
    private const val WINDOWS_EPOCH_SECONDS = 11_644_473_600L
    private const val FIRST_ROUND = 14
    private val initial = words(
        "6A09E667 BB67AE85 3C6EF372 A54FF53A 510E527F 9B05688C 1F83D9AB 5BE0CD19"
    )
    private val prefixState = words(
        "FD9FBEA2 91243CE7 BE499094 CD2E1E0A 6C006F49 04BD35AB FEB0A7E4 03EFFBD2"
    )
    private val prefixSchedule = words(
        "EB24BF9E 1558691F A0C09EE2 0CFA32BA A622EE8C D1DD9491 C0DD25A0 F9E70AB6 " +
            "F0C31573 7058CE4E 7188E606 00E5AB33 D258B060 72766564"
    )
    private val rounds = words(
        "428A2F98 71374491 B5C0FBCF E9B5DBA5 3956C25B 59F111F1 923F82A4 AB1C5ED5 " +
            "D807AA98 12835B01 243185BE 550C7DC3 72BE5D74 80DEB1FE 9BDC06A7 C19BF174 " +
            "E49B69C1 EFBE4786 0FC19DC6 240CA1CC 2DE92C6F 4A7484AA 5CB0A9DC 76F988DA " +
            "983E5152 A831C66D B00327C8 BF597FC7 C6E00BF3 D5A79147 06CA6351 14292967 " +
            "27B70A85 2E1B2138 4D2C6DFC 53380D13 650A7354 766A0ABB 81C2C92E 92722C85 " +
            "A2BFE8A1 A81A664B C24B8B70 C76C51A3 D192E819 D6990624 F40E3585 106AA070 " +
            "19A4C116 1E376C08 2748774C 34B0BCB5 391C0CB3 4ED8AA4A 5B9CCA4F 682E6FF3 " +
            "748F82EE 78A5636F 84C87814 8CC70208 90BEFFFA A4506CEB BEF9A3F7 C67178F2"
    )
    private val prefixCoefficients = words(
        "E82E91B1 44DE24C6 3BEB65BC C89C5933 8D1EC211 314EF5D5 E92491B1 " +
            "F0A5B9D5 06064CF3 DA79FA60 BED20560 89F9C9F8 35FA38C6 CB49E3C6"
    )
    private val prefixOffsets = words(
        "B32700D0 88DFF51D 29514038 B328CBDF D405B4D5 26E55F3C 607801C6 " +
            "82B2C1FB FA51A3DA 207CC464 3C3C74F3 D2D14B61 BB04A2C1 C5626167"
    )
    private val evenChain = words("CF98B111 87085B9F 12CEB96D 257E1D83")
    private val oddChain = words("A27416F5 D38396FF 7C932B89 BFA49F69")

    fun generate(unixSeconds: Long): String {
        val seconds = unixSeconds + WINDOWS_EPOCH_SECONDS
        val ticks = (seconds - seconds % 300) * 10_000_000
        val input = ("$ticks" + CLIENT_TOKEN).toByteArray(Charsets.US_ASCII)
        val digest = digest(input)
        val keys = ByteBuffer.wrap(digest).order(ByteOrder.LITTLE_ENDIAN)
        val prefix = checksum(input, keys.int or 1, keys.int or 1)
        return upperHex(prefix) + "-" + upperHex(digest)
    }

    private fun digest(input: ByteArray): ByteArray {
        val schedule = IntArray(64)
        for (index in 0 until 7) {
            val word = 14 + (index + 1) / 4
            schedule[word] = schedule[word] or ((input[index].toInt() and 255) shl ((6 - index) % 4 * 8))
        }
        for (index in 16..29) {
            val s1 = sigma1(schedule[index - 2])
            val s0 = sigma0(schedule[index - 15])
            val correction = when (index) {
                16 -> (s1 xor 0x000B92C0) - s1
                29 -> (s0 xor 0x059C0B80) - s0
                else -> 0
            }
            schedule[index] = prefixSchedule[index - 16] + s1 + s0 + schedule[index - 7] + correction
        }
        for (index in 30..63) schedule[index] = expandedWord(schedule, index)
            .let { if (index == 30) it + 0xC9DC06A7.toInt() - rounds[FIRST_ROUND] else it }
        val firstBlock = compress(initial, prefixState, schedule, FIRST_ROUND)

        val messageLength = 57 + input.size
        val blockCount = (messageLength + 72) / 64 - 1
        val tail = ByteBuffer.allocate(blockCount * 64)
        tail.put(input, 7, input.size - 7).put(0x80.toByte())
        tail.putLong(tail.capacity() - 8, messageLength.toLong() * 8)
        tail.rewind()
        var state = firstBlock
        repeat(blockCount) {
            for (index in 0..15) schedule[index] = tail.int
            for (index in 16..63) schedule[index] = expandedWord(schedule, index)
            state = compress(state, state, schedule, 0)
        }
        return ByteBuffer.allocate(32).apply { state.forEach { putInt(it) } }.array()
    }

    private fun compress(base: IntArray, start: IntArray, schedule: IntArray, first: Int): IntArray {
        val state = start.copyOf()
        for (index in first..63) {
            val a = state[0]
            val b = state[1]
            val c = state[2]
            val e = state[4]
            val f = state[5]
            val g = state[6]
            val constant = if (first == FIRST_ROUND && index == FIRST_ROUND) 0xC9DC06A7.toInt() else rounds[index]
            val choice = (e and f) xor (e.inv() and g)
            val majority = (a and b) xor (a and c) xor (b and c)
            val t1 = state[7] + (ror(e, 6) xor ror(e, 11) xor ror(e, 25)) + choice + constant + schedule[index]
            val t2 = (ror(a, 2) xor ror(a, 13) xor ror(a, 22)) + majority
            state.copyInto(state, destinationOffset = 1, startIndex = 0, endIndex = 7)
            state[4] += t1
            state[0] = t1 + t2
        }
        return IntArray(8) { base[it] + state[it] }
    }

    private fun expandedWord(schedule: IntArray, index: Int) = sigma1(schedule[index - 2]) +
        schedule[index - 7] + sigma0(schedule[index - 15]) + schedule[index - 16]

    private fun sigma1(value: Int) = ror(value, 17) xor ror(value, 19) xor (value ushr 10)
    private fun sigma0(value: Int) = ror(value, 7) xor ror(value, 18) xor (value ushr 3)
    private fun ror(value: Int, count: Int) = Integer.rotateRight(value, count)
    private fun swapHalves(value: Int) = ror(value, 16)

    private fun checksum(input: ByteArray, evenKey: Int, oddKey: Int): ByteArray {
        val payload = ByteBuffer.allocate((input.size + 8) / 8 * 8).order(ByteOrder.LITTLE_ENDIAN)
        payload.position(1)
        payload.put(input).rewind()
        val terms = IntArray(prefixCoefficients.size + payload.capacity() / 4)
        val offsets = IntArray(terms.size)
        val factor = 0x82893933.toInt()
        for (index in prefixCoefficients.indices) {
            terms[index] = prefixCoefficients[index] * factor * (if (index % 2 == 0) evenKey else oddKey)
            offsets[index] = prefixOffsets[index]
        }
        for (index in prefixCoefficients.size until terms.size) {
            val word = payload.int
            val even = index % 2 == 0
            terms[index] = word * if (even) evenKey else oddKey
            offsets[index] = swapHalves(word) * if (even) 0xEF0569FB.toInt() else 0xC31713DB.toInt()
        }
        terms[prefixCoefficients.size] += 0xF2F90B1A.toInt() * evenKey * factor
        offsets[prefixCoefficients.size] += 0x0B1A0000

        var totalOffset = 0
        var lastOffset = 0
        var totalChain = 0
        var lastChain = 0
        for (index in terms.indices) {
            val even = index % 2 == 0
            val shifted = swapHalves(offsets[index] + terms[index]) *
                (if (even) 0x76F50F34 else 0x1881CE3C)
            lastOffset = swapHalves(shifted) * (if (even) 0xC3EFEA97.toInt() else 0x35BD1EC9) + shifted
            totalOffset += lastOffset
            lastChain = lastChain * (if (even) evenKey else oddKey) + terms[index]
            for (coefficient in if (even) evenChain else oddChain) lastChain = swapHalves(lastChain) * coefficient
            totalChain += lastChain
        }
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(lastOffset xor lastChain).putInt(totalOffset xor totalChain).array()
    }

    private fun words(value: String) = value.split(' ').map { it.toUInt(16).toInt() }.toIntArray()
}

internal fun upperHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
    val hex = "0123456789ABCDEF"
    for (byte in bytes) {
        val value = byte.toInt() and 255
        append(hex[value ushr 4])
        append(hex[value and 15])
    }
}
