package com.fc.safe.desktop.chain

import com.fc.safe.desktop.DesktopKeyInfo
import com.fc.safe.desktop.fch.ChainRawTxInfo
import com.fc.safe.desktop.fch.TxHandler
import com.fc.safe.desktop.i18n.tr
import com.fc.safe.platform.macos.WalletSession
import com.google.gson.JsonParser
import core.crypto.KeyTools
import core.fch.RawTxInfo
import org.bitcoinj.fch.FchMainNetwork
import utils.Hex
import java.math.BigDecimal

/** Why Safe won't sign a request, worded for the user. */
class ChainRefusal(message: String) : Exception(message)

/** One line of the review: an address (or outpoint) and an amount. */
data class ChainLine(val address: String, val amount: String)

/**
 * What Safe shows before signing a request for BCH, BTC, DOGE, ETH, USDT or USDC, and the
 * signing itself: Safe for Android's `ChainTx` and `SignTxActivity` for other chains.
 * Everything shown is read from the bytes that are signed: the unsigned TX Safe builds
 * (UTXO chains) or the unsigned EIP-1559 TX it was given (ETH). The key is found from
 * the sender: on UTXO chains its public key hash is the FID's; on ETH each key's ETH
 * address is worked out and compared.
 */
class ChainReview private constructor(
    private val request: ChainRawTxInfo,
    private val chain: TxChain?,
    private val unsignedHex: String?,
    private val ethTx: EthTx?,
    val key: DesktopKeyInfo,
    /** "BCH · Bitcoin Cash". */
    val banner: String,
    val senderAddress: String,
) {
    /** What the TX pays, highlighted; on UTXO chains every requested output, even one to the sender. */
    val payments = mutableListOf<ChainLine>()
    /** Change back to the sender. */
    val change = mutableListOf<ChainLine>()
    /** OP_RETURN data. */
    val dataLines = mutableListOf<String>()
    /** Spent coins: outpoint (and, for a classic BTC coin, its address) and amount. */
    val spending = mutableListOf<ChainLine>()
    /** The rest, as label and value: sum and fee, or nonce, gas and fees. */
    val details = mutableListOf<Pair<String, String>>()

    data class Signed(val hex: String, val txid: String)

    /** Signs with the key's private key, decrypted for this call and wiped after. */
    fun sign(): Signed {
        val cipher = key.prikeyCipher ?: throw ChainRefusal(tr("Picked key has no private key (watch-only)"))
        val raw = WalletSession.decryptFromJson(cipher)
        val prikey = KeyTools.getPrikey32(raw)?.copyOf()
        raw.fill(0)
        prikey ?: throw ChainRefusal(tr("Decrypted value is not a valid 32-byte prikey"))
        try {
            if (ethTx != null) {
                val signed = ethTx.sign(prikey)
                // The TX signed is the one shown, and the sender's key signed it.
                if (!EthTx.unsignedOf(signed).equals(ethTx.unsignedHex(), ignoreCase = true) ||
                    !EthTx.signer(signed).contentEquals(EthAddress.parse(senderAddress))
                ) {
                    throw ChainRefusal(tr("Signing failed: the signed TX isn't the one shown"))
                }
                return Signed(signed, EthTx.txHash(signed))
            }
            val signed = TxHandler().signTx(request, prikey)
                ?: throw ChainRefusal(tr("Signing failed: the signed TX isn't the one shown"))
            if (!ChainTxDecoder.withoutSignatures(signed).equals(unsignedHex, ignoreCase = true) ||
                !ChainTxDecoder.allInputsSigned(signed)
            ) {
                throw ChainRefusal(tr("Signing failed: the signed TX isn't the one shown"))
            }
            return Signed(signed, SegwitTx.parse(signed).txid())
        } finally {
            prikey.fill(0)
        }
    }

    companion object {
        /** The chain a request names when it isn't FCH, else null: such a request never reads as an FCH spend. */
        fun otherChain(json: String): String? {
            val text = json.trim()
            if (!text.startsWith("{")) return null
            val chain = runCatching {
                JsonParser.parseString(text).asJsonObject.get("chain")?.takeIf { it.isJsonPrimitive }?.asString
            }.getOrNull()?.trim()
            return chain?.takeIf { it.isNotEmpty() && !it.equals("FCH", ignoreCase = true) }
        }

        /** Coins without trailing zeros: 120000 → "0.0012". */
        fun coins(satoshi: Long): String =
            BigDecimal.valueOf(satoshi).movePointLeft(8).stripTrailingZeros().toPlainString()

        /** The review of a request for another chain, its key found among [keys]. */
        fun review(json: String, keys: List<DesktopKeyInfo>): ChainReview {
            val request = runCatching { RawTxInfo.fromJson(json.trim(), ChainRawTxInfo::class.java) }.getOrNull()
                ?: throw ChainRefusal(tr("Not a transaction: %s", tr("unreadable JSON")))
            if (EthTx.CHAIN.equals(request.chain?.trim(), ignoreCase = true)) return reviewEth(request, keys)
            val chain = TxChain.of(request.chain)
                ?: throw ChainRefusal(cantSign(tr("Safe doesn't sign for this chain (%s)", request.chain ?: "")))
            TxHandler.checkChainRequest(request)?.let { throw ChainRefusal(cantSign(problemText(it, chain))) }

            val sender = request.sender?.takeIf { it.isNotBlank() } ?: request.inputs?.firstOrNull()?.owner
            val hash = sender?.let { chain.keyHash160(it) }
                ?: throw ChainRefusal(cantSign(tr("the sender is not a valid %s address", chain.name)))
            request.inputs.forEach { input ->
                if (input.owner != null && !hash.contentEquals(chain.anyKeyHash160(input.owner))) {
                    throw ChainRefusal(cantSign(tr("all inputs must belong to the sender")))
                }
            }
            val canonical = chain.hash160ToAddress(hash)
            val fid = KeyTools.hash160ToFchAddr(hash)
            val key = keys.firstOrNull { it.id == fid && !it.prikeyCipher.isNullOrBlank() }
                ?: throw ChainRefusal(cantSign(tr("no private key in Safe for %s", canonical)))
            request.sender = canonical

            val tx = TxHandler().createTx(request, FchMainNetwork.MAINNETWORK)
                ?: throw ChainRefusal(cantSign(tr("the inputs don't cover the outputs")))
            val unsignedHex = Hex.toHex(tx.bitcoinSerialize())
            val review = ChainReview(
                request, chain, unsignedHex, null, key,
                "${chain.name} · ${chain.displayName}", canonical,
            )
            // Safe writes the requested outputs first, then the change: those are payments
            // even when they pay the sender; an output after them is change only if it goes
            // back to the sender.
            val outputs = ChainTxDecoder.outputs(unsignedHex, chain)
            val paymentCount = request.outputs?.size ?: 0
            outputs.forEachIndexed { i, out ->
                val address = out.address
                if (address == null) {
                    review.dataLines += out.data ?: out.scriptHex
                    return@forEachIndexed
                }
                val line = ChainLine(address, "${coins(out.value)} ${chain.unit}")
                if (i >= paymentCount && chain.anyKeyHash160(address).contentEquals(hash)) review.change += line
                else review.payments += line
            }
            var spendingSum = 0L
            request.inputs.forEach { cash ->
                spendingSum += cash.value
                var outpoint = "${cash.birthTxId}:${cash.birthIndex}"
                if (chain == TxChain.BTC && chain.isLegacyInput(cash.owner)) outpoint += "\n${cash.owner}"
                review.spending += ChainLine(outpoint, "${coins(cash.value)} ${chain.unit}")
            }
            val fee = spendingSum - outputs.sumOf { it.value }
            val rate = request.feeRate?.let {
                ", " + BigDecimal.valueOf(it).movePointRight(5).stripTrailingZeros().toPlainString() + " " + chain.feeRateUnit()
            } ?: ""
            review.details += tr("Sum") to "${coins(spendingSum)} ${chain.unit}"
            review.details += tr("Fee") to "${coins(fee)} ${chain.unit} ($fee sat$rate)"
            return review
        }

        private fun reviewEth(request: ChainRawTxInfo, keys: List<DesktopKeyInfo>): ChainReview {
            val tx = runCatching { EthTx.parseUnsigned(request.unsignedTx) }.getOrNull()
                ?: throw ChainRefusal(cantSign(tr("this isn't an Ethereum EIP-1559 transaction Safe can read")))
            tx.check()?.let { throw ChainRefusal(cantSign(ethProblemText(it))) }
            val sender = EthAddress.parse(request.sender)
                ?: throw ChainRefusal(cantSign(tr("the sender is not a valid %s address", EthTx.CHAIN)))
            val key = keys.firstOrNull { k ->
                !k.prikeyCipher.isNullOrBlank() && k.pubkey != null &&
                    runCatching { EthAddress.fromPubkey(Hex.fromHex(k.pubkey)).contentEquals(sender) }.getOrDefault(false)
            } ?: throw ChainRefusal(cantSign(tr("no private key in Safe for %s", EthAddress.checksum(sender))))
            val review = ChainReview(request, null, null, tx, key, "ETH · Ethereum", EthAddress.checksum(sender))
            review.payments += ChainLine(EthAddress.checksum(tx.recipient()), tx.amountText())
            tx.token()?.let { review.details += tr("Token contract") to "${it.symbol} ${EthAddress.checksum(it.contract)}" }
            review.details += tr("Nonce") to tx.nonce.toString()
            review.details += tr("Gas limit") to tx.gasLimit.toString()
            review.details += tr("Max fee per gas") to "${EthTx.gwei(tx.maxFeePerGas)} gwei"
            review.details += tr("Priority fee per gas") to "${EthTx.gwei(tx.maxPriorityFeePerGas)} gwei"
            review.details += tr("Max network fee") to "${EthTx.ether(tx.maxFee())} ETH"
            return review
        }

        private fun cantSign(reason: String) = tr("Can't sign: %s", reason)

        fun problemText(problem: TxHandler.ChainProblem, chain: TxChain): String = when (problem) {
            TxHandler.ChainProblem.UNKNOWN_CHAIN -> tr("Safe doesn't sign for this chain (%s)", chain.name)
            TxHandler.ChainProblem.NO_INPUT -> tr("the request has no inputs")
            TxHandler.ChainProblem.MULTISIG -> tr("multisig is supported on FCH only")
            TxHandler.ChainProblem.SCRIPT_INPUT -> tr("time-locked and script inputs are supported on FCH only")
            TxHandler.ChainProblem.SCRIPT_OUTPUT -> tr("time-locked and script outputs are supported on FCH only")
            TxHandler.ChainProblem.BAD_INPUT -> tr("an input is malformed or not from a %s address", chain.name)
            TxHandler.ChainProblem.BAD_OUTPUT_ADDRESS -> tr("an output address is not a valid %s address", chain.name)
            TxHandler.ChainProblem.DUST_OUTPUT -> tr("an output is too small to be relayed (dust)")
            TxHandler.ChainProblem.BAD_CHANGE_ADDRESS -> tr("the change address is not a valid %s address", chain.name)
            TxHandler.ChainProblem.FEE_TOO_LOW -> tr("the fee rate is below the network minimum")
            TxHandler.ChainProblem.FEE_TOO_HIGH -> tr("the fee rate is above Safe's limit for %s", chain.name)
            TxHandler.ChainProblem.NOT_ENOUGH -> tr("the inputs don't cover the outputs")
            TxHandler.ChainProblem.PREV_TX_MISSING ->
                tr("an input comes without its previous transaction (classic 1… BTC and DOGE coins need it)")
            TxHandler.ChainProblem.PREV_TX_MISMATCH ->
                tr("a previous transaction doesn't match its input (txid, index, amount or address)")
        }

        fun ethProblemText(problem: EthTx.Problem): String = when (problem) {
            EthTx.Problem.WRONG_CHAIN -> tr("the transaction is not for Ethereum mainnet (chain ID 1)")
            EthTx.Problem.ACCESS_LIST -> tr("the transaction has an access list")
            EthTx.Problem.NO_RECIPIENT -> tr("the transaction has no valid recipient")
            EthTx.Problem.ZERO_AMOUNT -> tr("the amount is 0")
            EthTx.Problem.UNKNOWN_CALL ->
                tr("it calls a contract: Safe signs only ETH transfers and USDT or USDC transfers")
            EthTx.Problem.GAS_LIMIT -> tr("the gas limit is outside what Safe signs")
            EthTx.Problem.BAD_FEE -> tr("the gas price is not valid")
            EthTx.Problem.FEE_TOO_HIGH -> tr("the network fee can exceed 0.05 ETH, Safe's limit")
            else -> tr("this isn't an Ethereum EIP-1559 transaction Safe can read")
        }
    }
}
