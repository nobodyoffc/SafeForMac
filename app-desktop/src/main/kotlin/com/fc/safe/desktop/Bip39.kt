package com.fc.safe.desktop

import core.crypto.Hash
import core.crypto.KeyTools
import java.math.BigInteger
import java.text.Normalizer
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * BIP39 mnemonic phrases, BIP32 derivation and the addresses other wallets
 * show, for porting keys out of another wallet's phrase (`MnemonicKeyDialog`).
 * Safe reads a phrase once to do that; it never makes or keeps one.
 *
 * Kept here rather than in FC-JDK because v0.2 has neither the seed nor the
 * BIP32 derivation, and its bech32 encoder packs the witness version with the
 * program (fixed in Freeverse 775c1f8, not yet released). The same code as
 * Freer/Safe for Android's `KeyTools` and Freer's Swift `Bip39`/`Bip32`; the
 * vectors in `MnemonicSmoke` are the ones all of them pin.
 */
internal object Bip39 {

    class Failure(val kind: Kind, val detail: String = "") : IllegalArgumentException("$kind $detail") {
        enum class Kind { EMPTY, WORD_COUNT, UNKNOWN_WORD, CHECKSUM }
    }

    val words: List<String> by lazy {
        val stream = Bip39::class.java.getResourceAsStream("/bip39-english.txt")
            ?: error("BIP39 word list missing from the classpath")
        stream.bufferedReader().useLines { lines -> lines.map { it.trim() }.filter { it.isNotEmpty() }.toList() }
            .also { check(it.size == 2048) { "BIP39 word list has ${it.size} words" } }
    }
    private val index: Map<String, Int> by lazy { words.withIndex().associate { it.value to it.index } }

    fun isWord(word: String) = word in index

    /** NFKD, lower case, words joined by single spaces: the form BIP39 hashes. */
    fun normalize(mnemonic: String): String =
        Normalizer.normalize(mnemonic, Normalizer.Form.NFKD).lowercase(Locale.ROOT)
            .split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    /**
     * The entropy a phrase encodes. Reports, in this order, a word not in the
     * list, the word count, then the checksum.
     */
    fun entropy(mnemonic: String): ByteArray {
        val ws = normalize(mnemonic).split(" ").filter { it.isNotEmpty() }
        if (ws.isEmpty()) throw Failure(Failure.Kind.EMPTY)
        val idx = ws.map { index[it] ?: throw Failure(Failure.Kind.UNKNOWN_WORD, it) }
        if (ws.size !in 12..24 || ws.size % 3 != 0) throw Failure(Failure.Kind.WORD_COUNT, ws.size.toString())
        val bits = BooleanArray(ws.size * 11)
        idx.forEachIndexed { w, i -> for (b in 0 until 11) bits[w * 11 + b] = (i shr (10 - b)) and 1 == 1 }
        val checksumBits = ws.size / 3
        val entropyBits = bits.size - checksumBits
        val entropy = ByteArray(entropyBits / 8) { byte ->
            var v = 0
            for (b in 0 until 8) v = (v shl 1) or (if (bits[byte * 8 + b]) 1 else 0)
            v.toByte()
        }
        val hash = Hash.sha256(entropy)
        for (i in 0 until checksumBits) {
            val expected = (hash[i / 8].toInt() shr (7 - i % 8)) and 1 == 1
            if (bits[entropyBits + i] != expected) throw Failure(Failure.Kind.CHECKSUM)
        }
        return entropy
    }

    /** PBKDF2-HMAC-SHA512, 2048 rounds, salt "mnemonic" + passphrase (NFKD). */
    fun seed(mnemonic: String, passphrase: String = ""): ByteArray {
        val password = normalize(mnemonic).toByteArray(Charsets.UTF_8)
        if (password.isEmpty()) throw Failure(Failure.Kind.EMPTY)
        val salt = Normalizer.normalize("mnemonic$passphrase", Normalizer.Form.NFKD).toByteArray(Charsets.UTF_8)
        val mac = Mac.getInstance("HmacSHA512").apply { init(SecretKeySpec(password, "HmacSHA512")) }
        // One 64-byte block: the seed is exactly one HMAC-SHA512 output long.
        var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val t = u.copyOf()
        repeat(2047) {
            u = mac.doFinal(u)
            for (k in t.indices) t[k] = (t[k].toInt() xor u[k].toInt()).toByte()
        }
        return t
    }
}

internal object Bip32 {
    const val HARDENED = 0x80000000.toInt()
    private val N = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)

    /** The 32-byte private key at [path] under a BIP39 seed. */
    fun privateKey(seed: ByteArray, path: IntArray): ByteArray {
        var i = hmacSha512("Bitcoin seed".toByteArray(), seed)
        var key = i.copyOfRange(0, 32)
        var chain = i.copyOfRange(32, 64)
        val master = BigInteger(1, key)
        require(master.signum() > 0 && master < N) { "Invalid BIP32 master key" }
        for (index in path) {
            val data = if (index and HARDENED != 0) byteArrayOf(0) + key else KeyTools.prikeyToPubkey(key)
            i = hmacSha512(chain, data + byteArrayOf((index ushr 24).toByte(), (index ushr 16).toByte(), (index ushr 8).toByte(), index.toByte()))
            val tweak = BigInteger(1, i.copyOfRange(0, 32))
            check(tweak < N) { "Invalid BIP32 child key; use the next index" }
            val child = tweak.add(BigInteger(1, key)).mod(N)
            check(child.signum() != 0) { "Invalid BIP32 child key; use the next index" }
            key.fill(0)
            key = to32(child.toByteArray())
            chain = i.copyOfRange(32, 64)
        }
        return key
    }

    /** `m/44'/0'/0'/0/5`; h, H and the curly ’ ′ a keyboard may type also mark hardened. */
    fun parsePath(text: String): IntArray {
        val path = plain(text)
        if (path == "m" || path == "M") return IntArray(0)
        require(path.startsWith("m/") || path.startsWith("M/")) { "Path must start with m/" }
        return path.substring(2).split("/").map { level ->
            val hardened = level.endsWith("'") || level.endsWith("h") || level.endsWith("H")
            val digits = if (hardened) level.dropLast(1) else level
            require(digits.isNotEmpty() && digits.length <= 10 && digits.all { it in '0'..'9' }) { "Bad path level: $level" }
            val value = digits.toLong()
            require(value < 0x80000000L) { "Path index too large: $level" }
            if (hardened) value.toInt() or HARDENED else value.toInt()
        }.toIntArray()
    }

    fun format(path: IntArray): String =
        (listOf("m") + path.map { if (it and HARDENED != 0) "${it and HARDENED.inv()}'" else "$it" }).joinToString("/")

    /** The template's `i` level becomes [index]; without one, the index is appended. */
    fun path(template: String, index: Int): IntArray {
        val text = plain(template)
        val levels = text.split("/").toMutableList()
        var found = false
        for (n in 1 until levels.size) {
            if (levels[n] in setOf("i", "i'", "ih", "iH")) {
                require(!found) { "Only one i level" }
                levels[n] = index.toString() + levels[n].drop(1)
                found = true
            }
        }
        return parsePath(if (found) levels.joinToString("/") else "$text/$index")
    }

    private fun plain(text: String) = text.filterNot { it.isWhitespace() }.replace('’', '\'').replace('′', '\'')

    private fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA512").apply { init(SecretKeySpec(key, "HmacSHA512")) }.doFinal(data)

    private fun to32(b: ByteArray): ByteArray =
        if (b.size >= 32) b.copyOfRange(b.size - 32, b.size) else ByteArray(32 - b.size) + b
}

/** The addresses another wallet would have shown for a compressed pubkey. */
internal object WalletAddresses {
    fun fid(pubkey33: ByteArray): String = KeyTools.pubkeyToFchAddr(pubkey33)
    fun btcP2pkh(pubkey33: ByteArray): String = base58Check(0x00, hash160(pubkey33))
    fun btcP2shP2wpkh(pubkey33: ByteArray): String =
        base58Check(0x05, hash160(byteArrayOf(0x00, 0x14) + hash160(pubkey33)))
    fun btcP2wpkh(pubkey33: ByteArray): String = segwitV0("bc", hash160(pubkey33))
    fun ltc(pubkey33: ByteArray): String = base58Check(0x30, hash160(pubkey33))
    fun doge(pubkey33: ByteArray): String = base58Check(0x1e, hash160(pubkey33))
    fun eth(pubkey33: ByteArray): String = eip55(KeyTools.pubkeyToEthAddr(pubkey33))
    fun trx(pubkey33: ByteArray): String = KeyTools.pubkeyToTrxAddr(utils.Hex.toHex(pubkey33))

    fun eip55(address: String): String {
        val hex = address.removePrefix("0x").removePrefix("0X").lowercase(Locale.ROOT)
        val hash = Hash.sha3(hex.toByteArray(Charsets.US_ASCII))
        return "0x" + hex.mapIndexed { i, c ->
            val nibble = (hash[i / 2].toInt() shr (if (i % 2 == 0) 4 else 0)) and 0x0f
            if (nibble >= 8) c.uppercaseChar() else c
        }.joinToString("")
    }

    private fun hash160(data: ByteArray) = Hash.Ripemd160(Hash.sha256(data))

    private const val B58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

    private fun base58Check(version: Int, payload: ByteArray): String {
        val body = byteArrayOf(version.toByte()) + payload
        val raw = body + Hash.sha256x2(body).copyOfRange(0, 4)
        var n = BigInteger(1, raw)
        val sb = StringBuilder()
        val fiftyEight = BigInteger.valueOf(58)
        while (n.signum() > 0) {
            val (q, r) = n.divideAndRemainder(fiftyEight)
            sb.append(B58[r.toInt()])
            n = q
        }
        raw.takeWhile { it.toInt() == 0 }.forEach { _ -> sb.append('1') }
        return sb.reverse().toString()
    }

    private const val BECH32 = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"

    /** BIP173: the witness version is a 5-bit value of its own, ahead of the program. */
    private fun segwitV0(hrp: String, program: ByteArray): String {
        val data = mutableListOf(0)
        var acc = 0
        var bits = 0
        for (b in program) {
            acc = (acc shl 8) or (b.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                data += (acc shr bits) and 31
            }
        }
        if (bits > 0) data += (acc shl (5 - bits)) and 31
        val values = hrp.map { it.code shr 5 } + 0 + hrp.map { it.code and 31 } + data + List(6) { 0 }
        val mod = polymod(values) xor 1
        val checksum = (0 until 6).map { (mod shr (5 * (5 - it))) and 31 }
        return hrp + "1" + (data + checksum).joinToString("") { BECH32[it].toString() }
    }

    private fun polymod(values: List<Int>): Int {
        val gen = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)
        var chk = 1
        for (v in values) {
            val top = chk ushr 25
            chk = ((chk and 0x1ffffff) shl 5) xor v
            for (i in 0 until 5) if ((top shr i) and 1 == 1) chk = chk xor gen[i]
        }
        return chk
    }
}
