package com.fc.safe.desktop

import core.crypto.KeyTools
import utils.Hex
import kotlin.system.exitProcess

/**
 * BIP39 / BIP32 / address vectors for [Bip39], [Bip32] and [WalletAddresses]:
 * the published values Freer and Safe for Android's `MnemonicTest` and
 * Freer's Swift `MnemonicTests` pin too.
 *
 * Run: `./gradlew :app-desktop:mnemonicSmoke`
 */
fun main() {
    val about = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
    var failures = 0
    fun check(name: String, expected: Any?, actual: () -> Any?) {
        val got = runCatching(actual).getOrElse { "threw $it" }
        if (got == expected) println("ok    $name") else { failures++; println("FAIL  $name\n      expected $expected\n      got      $got") }
    }
    fun throws(name: String, block: () -> Unit) {
        val threw = runCatching(block).isFailure
        if (threw) println("ok    $name") else { failures++; println("FAIL  $name: did not throw") }
    }
    fun pub(path: String) = KeyTools.prikeyToPubkey(Bip32.privateKey(Bip39.seed(about), Bip32.parsePath(path)))

    check("word list", 2048) { Bip39.words.size }
    check("seed TREZOR",
        "c55257c360c07c72029aebc1b53c05ed0362ada38ead3e3e9efa3708e53495531f09a6987599d18264c1e1c92f2cf141630c7a3c4ab7c81b2f001698e7463b04") {
        Hex.toHex(Bip39.seed(about, "TREZOR"))
    }
    val messy = "  Abandon abandon\nabandon  abandon abandon abandon abandon abandon abandon abandon abandon ABOUT \n"
    check("messy whitespace normalises", about) { Bip39.normalize(messy) }
    check("entropy of about", 16) { Bip39.entropy(about).size }
    throws("bad checksum") { Bip39.entropy(about.replace("about", "abandon")) }
    throws("unknown word") { Bip39.entropy(about.replace("about", "aboutt")) }
    throws("word count") { Bip39.entropy("abandon abandon about") }

    check("BIP44 BTC", "1LqBGSKuX5yYUonjxT5qGfpUsXKYYWeabA") { WalletAddresses.btcP2pkh(pub("m/44'/0'/0'/0/0")) }
    check("BIP49 BTC", "37VucYSaXLCAsxYyAPfbSi9eh4iEcbShgf") { WalletAddresses.btcP2shP2wpkh(pub("m/49'/0'/0'/0/0")) }
    check("BIP84 BTC", "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu") { WalletAddresses.btcP2wpkh(pub("m/84'/0'/0'/0/0")) }
    check("ETH", "0x9858EfFD232B4033E47d90003D41EC34EcaEda94") { WalletAddresses.eth(pub("m/44'/60'/0'/0/0")) }
    check("EIP-55 vector", "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed") {
        WalletAddresses.eip55("0x5aaeb6053f3e94c9b9a09f33669435e7ef1beaed")
    }
    check("DOGE", "DBus3bamQjgJULBJtYXpEzDWQRwF5iwxgC") { WalletAddresses.doge(pub("m/44'/3'/0'/0/0")) }
    check("LTC", "LUWPbpM43E2p7ZSh8cyTBEkvpHmr3cB8Ez") { WalletAddresses.ltc(pub("m/44'/2'/0'/0/0")) }
    check("TRX", "TUEZSdKsoDHQMeZwihtdoBiN46zxhGWYdH") { WalletAddresses.trx(pub("m/44'/195'/0'/0/0")) }

    check("path format", "m/44'/0'/7'/0/12") { Bip32.format(Bip32.parsePath("m/44'/0h/7H/0/12")) }
    check("curly apostrophes", "m/44'/0'/0'") { Bip32.format(Bip32.parsePath("m/44’/0′/0'")) }
    check("template i", "m/44'/60'/3'/0/0") { Bip32.format(Bip32.path("m/44'/60'/i'/0/0", 3)) }
    check("template appended", "m/0'/0/9") { Bip32.format(Bip32.path("m/0'/0", 9)) }
    for (bad in listOf("44'/0'", "m/44'//0", "m/2147483648", "m/-1")) throws("bad path $bad") { Bip32.parsePath(bad) }

    if (failures > 0) { println("$failures failed"); exitProcess(1) }
    println("All mnemonic checks passed")
}
