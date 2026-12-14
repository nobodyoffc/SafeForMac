package com.fc.safe.desktop.fch;

import core.fch.RawTxInfo;

import java.util.Map;

/**
 * FC-JDK's {@link RawTxInfo} with the fields Safe for Android added for other chains:
 * MyCoins sends a request for BCH, BTC, DOGE or ETH (USDT and USDC too) in the same
 * document. Read a request with {@code RawTxInfo.fromJson(json, ChainRawTxInfo.class)}.
 */
public class ChainRawTxInfo extends RawTxInfo {
    /** FCH (default when absent), BCH, BTC, DOGE or ETH. See {@code TxChain}. */
    private String chain;
    /**
     * BTC classic 1… and DOGE inputs: their previous TXs (hex), by txid. Their signature
     * doesn't commit to the amount, so Safe reads each input's value and script from here.
     */
    private Map<String, String> prevTxs;
    /** ETH (USDT and USDC too): the unsigned EIP-1559 TX hex Safe signs. */
    private String unsignedTx;
    /** Android's name for {@code senderMultisig}; any value marks a multisig spend. */
    private Object multisign;

    public String getChain() { return chain; }
    public void setChain(String chain) { this.chain = chain; }
    public Map<String, String> getPrevTxs() { return prevTxs; }
    public void setPrevTxs(Map<String, String> prevTxs) { this.prevTxs = prevTxs; }
    public String getUnsignedTx() { return unsignedTx; }
    public void setUnsignedTx(String unsignedTx) { this.unsignedTx = unsignedTx; }

    /** The request's chain; null (FCH) for a plain {@link RawTxInfo}. */
    public static String chainOf(RawTxInfo info) {
        return info instanceof ChainRawTxInfo c ? c.chain : null;
    }

    /** Whether the request spends from a multisig, under either name. */
    public static boolean isMultisig(RawTxInfo info) {
        return info.getSenderMultisig() != null || (info instanceof ChainRawTxInfo c && c.multisign != null);
    }

    public static Map<String, String> prevTxsOf(RawTxInfo info) {
        return info instanceof ChainRawTxInfo c ? c.prevTxs : null;
    }
}
