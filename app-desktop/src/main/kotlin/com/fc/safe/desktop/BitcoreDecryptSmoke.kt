package com.fc.safe.desktop

import com.fc.safe.desktop.screens.decryptOne
import kotlin.system.exitProcess

/**
 * The Decrypt screen's own parse + dispatch on a raw Bitcore ECIES encbuf
 * (base64, no FC bundle prefix) with a WIF key. The key was published on
 * chain for testing.
 */
fun main() {
    val cipher = "AjQ321DsRxzknCSTXXwv03kEtdf5foM6J26GgqZzCFCQV5+m2Z93aX5k6oJypc1JnEroQUfuSmZPW74iluhxt3OZdmpnCF8JDJsJW2CDacPBFE/ufnGsP3U+YfhBLWSGGg=="
    val wif = "L2bHRej6Fxxipvb4TiR5bu1rkT3tRp8yWEsUy4R1Zb8VMm2x7sd8"
    val plain = decryptOne(cipher, wif, null)
    if (plain != "hello") {
        println("FAIL: got '$plain'")
        exitProcess(1)
    }
    println("OK: Bitcore cipher -> '$plain'")
}
