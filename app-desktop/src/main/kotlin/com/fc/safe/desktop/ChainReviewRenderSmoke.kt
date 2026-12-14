package com.fc.safe.desktop

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fc.safe.desktop.chain.ChainRefusal
import com.fc.safe.desktop.chain.ChainReview
import com.fc.safe.desktop.chain.EthAddress
import com.fc.safe.desktop.ui.ChainReviewCard
import com.google.gson.JsonParser
import core.crypto.KeyTools
import org.jetbrains.skia.EncodedImageFormat
import utils.Hex
import java.io.File

/**
 * Renders the review Safe shows before signing a BCH, BTC, DOGE and USDT request from
 * the Android vectors (key 0x11…11) to build/chain-review.png, and checks that each
 * request finds its key and that refused requests are refused with words, not a crash.
 * The key's cipher is a placeholder: the review never decrypts.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val vectors = JsonParser.parseString(File("vectors/chains/android-chain-vectors.json").readText()).asJsonArray
        .associate { it.asJsonObject["name"].asString to it.asJsonObject }
    val pubkey = KeyTools.prikeyToPubkey(ByteArray(32) { 0x11 })
    val key = DesktopKeyInfo().apply {
        id = KeyTools.pubkeyToFchAddr(pubkey)
        this.pubkey = Hex.toHex(pubkey)
        prikeyCipher = "placeholder"
        label = "Test key"
    }
    val ethSender = EthAddress.checksum(EthAddress.fromPubkey(pubkey))
    fun requestOf(name: String): String {
        val v = vectors.getValue(name)
        return v["json"]?.asString
            ?: """{"chain":"ETH","sender":"$ethSender","unsignedTx":"${v["unsignedTx"].asString}"}"""
    }

    var failed = 0
    val reviews = listOf("bch-opreturn-p2sh", "btc-mixed", "doge-mycoins", "usdt").map { name ->
        val r = ChainReview.review(requestOf(name), listOf(key))
        println("$name: ${r.banner}, ${r.payments.size} payment(s), ${r.change.size} change, key ${r.key.id}")
        r
    }
    for (name in listOf("bch-dust-output", "btc-prev-missing", "approve", "unknown-chain")) {
        try {
            ChainReview.review(requestOf(name), listOf(key))
            println("FAIL $name: not refused"); failed++
        } catch (e: ChainRefusal) {
            println("$name refused: ${e.message}")
        }
    }
    try {
        ChainReview.review(requestOf("bch-mycoins"), emptyList())
        println("FAIL no key: not refused"); failed++
    } catch (e: ChainRefusal) {
        println("no key refused: ${e.message}")
    }
    if (ChainReview.otherChain(requestOf("bch-mycoins")) != "BCH" || ChainReview.otherChain("""{"chain":"FCH"}""") != null) {
        println("FAIL otherChain"); failed++
    }

    val scene = ImageComposeScene(width = 2000, height = 1100) {
        Surface(Modifier.fillMaxSize()) {
            Row(Modifier.padding(12.dp)) {
                reviews.forEach { ChainReviewCard(it, Modifier.width(480.dp).padding(end = 16.dp)) }
            }
        }
    }
    val png = scene.render().encodeToData(EncodedImageFormat.PNG)!!.bytes
    File("app-desktop/build/chain-review.png").apply { parentFile.mkdirs() }.writeBytes(png)
    scene.close()
    println(if (failed == 0) "CHAIN REVIEW PASSED" else "CHAIN REVIEW FAILED ($failed)")
    if (failed != 0) kotlin.system.exitProcess(1)
}
