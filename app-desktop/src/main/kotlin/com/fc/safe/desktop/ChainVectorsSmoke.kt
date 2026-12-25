package com.fc.safe.desktop

import com.fc.safe.desktop.chain.EthTx
import com.fc.safe.desktop.fch.ChainRawTxInfo
import com.fc.safe.desktop.fch.TxHandler
import com.google.gson.JsonParser
import core.crypto.KeyTools
import core.fch.RawTxInfo
import org.bitcoinj.fch.FchMainNetwork
import utils.Hex
import java.io.File
import kotlin.system.exitProcess

/**
 * Requests for BCH, BTC, DOGE and ETH (USDT, USDC) from `vectors/chains/android-chain-vectors.json`:
 * what Safe for Android (FC-AJDK, key 0x11…11) makes of each, written by its own tests,
 * whose signed bytes are MyCoins' own. SafeForMac's port must give the same: the same
 * refusal, or the same fee, unsigned TX and signed TX.
 */
fun main() {
    val file = File("vectors/chains/android-chain-vectors.json").takeIf { it.exists() }
        ?: File("../vectors/chains/android-chain-vectors.json")
    val vectors = JsonParser.parseString(file.readText()).asJsonArray
    val key = ByteArray(32) { 0x11 }
    var failed = 0
    for (element in vectors) {
        val v = element.asJsonObject
        val name = v["name"].asString
        val want = v["problem"]?.asString
        val problems = mutableListOf<String>()
        fun expect(ok: Boolean, what: String) { if (!ok) problems += what }
        try {
            if (v.has("json")) {
                val r = RawTxInfo.fromJson(v["json"].asString, ChainRawTxInfo::class.java)
                val got = TxHandler.checkChainRequest(r)?.name
                expect(got == want, "problem $got, want $want")
                if (want == null) {
                    expect(TxHandler.calcFee(r).fee() == v["fee"].asLong, "fee ${TxHandler.calcFee(r).fee()}")
                    val unsigned = Hex.toHex(TxHandler().createTx(r, FchMainNetwork.MAINNETWORK).bitcoinSerialize())
                    expect(unsigned == v["unsigned"].asString, "unsigned TX")
                    expect(TxHandler().signTx(r, key.copyOf()) == v["signed"].asString, "signed TX")
                }
            } else {
                val tx = try { EthTx.parseUnsigned(v["unsignedTx"].asString) } catch (e: Exception) { null }
                val got = if (tx == null) "MALFORMED" else tx.check()?.name
                expect(got == want, "problem $got, want $want")
                if (want == null && tx != null) {
                    val signed = tx.sign(key.copyOf())
                    expect(signed == v["signed"].asString, "signed TX")
                    expect(EthTx.unsignedOf(signed) == v["unsignedTx"].asString, "unsigned of signed")
                    expect(tx.amountText() == v["amountText"].asString, "amount ${tx.amountText()}")
                    expect(EthTx.ether(tx.maxFee()) == v["maxFee"].asString, "max fee ${EthTx.ether(tx.maxFee())}")
                    expect(EthTx.txHash(signed) == v["txHash"].asString, "TX hash")
                }
            }
        } catch (e: Exception) {
            problems += "threw $e"
        }
        if (problems.isEmpty()) println("ok    $name") else { failed++; println("FAIL  $name: ${problems.joinToString("; ")}") }
    }
    // FCH has no vectors here: change of exactly 546 is kept, 545 goes to the fee.
    // One input, one payment: 10 + 141 + 34 = 185 bytes at 1 sat/byte, 219 with change.
    val fid = KeyTools.prikeyToFid(key)
    for ((change, fee, outputs) in listOf(Triple(546L, 219L, 2), Triple(545L, 185L, 1))) {
        val r = RawTxInfo.fromJson(
            """{"sender":"$fid","feeRate":0.00001,"inputs":[{"owner":"$fid","value":1000000,""" +
                """"birthTxId":"${"ab".repeat(32)}","birthIndex":0}],"outputs":[{"owner":"$fid","value":${1000000L - 219 - change}}]}""",
            ChainRawTxInfo::class.java,
        )
        val gotFee = TxHandler.calcFee(r).fee()
        val gotOutputs = TxHandler().createTx(r, FchMainNetwork.MAINNETWORK).outputs.map { it.value.value }
        val ok = gotFee == fee && gotOutputs.size == outputs && (outputs == 1 || gotOutputs[1] == change)
        if (ok) println("ok    fch-change-$change") else { failed++; println("FAIL  fch-change-$change: fee $gotFee, outputs $gotOutputs") }
    }
    println(if (failed == 0) "CHAIN VECTORS PASSED (${vectors.size()})" else "CHAIN VECTORS FAILED $failed of ${vectors.size()}")
    exitProcess(if (failed == 0) 0 else 1)
}
