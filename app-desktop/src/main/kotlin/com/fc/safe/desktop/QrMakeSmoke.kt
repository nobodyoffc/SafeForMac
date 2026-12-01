package com.fc.safe.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fc.safe.desktop.qr.QrDecode
import com.fc.safe.desktop.ui.CopyableField
import com.fc.safe.desktop.ui.CryptoIoBlock
import com.fc.safe.desktop.backup.ExportItem
import com.fc.safe.desktop.ui.QrChunks
import com.fc.safe.desktop.ui.QrDensity
import com.fc.safe.desktop.ui.qrFileNames
import com.fc.safe.desktop.ui.QrShowPanel
import com.fc.safe.desktop.ui.encodeQrMatrix
import com.fc.safe.desktop.ui.qrMatrixToImage
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/**
 * Checks the make-QR path end to end: split a payload, encode every
 * chunk, rasterise it the way "Save PNG…" does, and read it back with
 * the same decoder the scan-QR button uses. Concatenated chunks must
 * equal the original — that's the contract the receiving device relies
 * on, and nothing else in the app would catch a break in it.
 *
 * Also renders the on-screen shapes (a code at display size, a result
 * box with the icon, a detail row) to build/qr-make-smoke.png so the
 * layout can be eyeballed without clicking through the app.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    var failures = 0

    val cases = linkedMapOf(
        "FID" to "FEk41Kqjar45fLDriztUDTUkdki7dBAg5R",
        "prikey hex" to "a".repeat(64),
        "at the standard limit" to "x".repeat(QrDensity.STANDARD.maxBytes),
        "one byte over the standard limit" to "x".repeat(QrDensity.STANDARD.maxBytes + 1),
        "signed tx JSON" to buildString {
            append("{\"txHex\":\"")
            repeat(60) { append("0123456789abcdef") }
            append("\",\"note\":\"multi-part payload\"}")
        },
        "unicode + emoji" to ("交易签名 ✅ ".repeat(80)),
        // 4-byte code points (surrogate pairs in UTF-16) straddling every
        // boundary: one byte of ASCII shifts them off 4-byte alignment.
        "CJK Ext-B + emoji, misaligned" to ("x" + "𠀀𠮷😀".repeat(200)),
        "Chinese, misaligned" to ("xy" + "密签备份".repeat(200)),
    )

    for (density in QrDensity.entries) for ((name, payload) in cases) {
        val tag = "$name @ ${density.name}"
        val chunks = QrChunks.split(payload, density.maxBytes)
        val rejoined = chunks.joinToString("")
        if (rejoined != payload) {
            println("FAIL [$tag] split/rejoin mismatch")
            failures++
            continue
        }

        val oversized = chunks.filter {
            it.toByteArray(Charsets.UTF_8).size > density.maxBytes
        }
        if (oversized.isNotEmpty()) {
            println("FAIL [$tag] ${oversized.size} chunk(s) over ${density.maxBytes} bytes")
            failures++
            continue
        }

        // Every chunk must be well-formed UTF-16 on its own: a lone
        // surrogate is a character cut in half.
        val torn = chunks.indexOfFirst { c ->
            c.isNotEmpty() && (Character.isLowSurrogate(c.first()) || Character.isHighSurrogate(c.last()))
        }
        if (torn >= 0) {
            println("FAIL [$tag] chunk ${torn + 1} cuts a character in half")
            failures++
            continue
        }

        val decoded = StringBuilder()
        var decodeFailed = false
        for ((i, chunk) in chunks.withIndex()) {
            val matrix = encodeQrMatrix(chunk)
            if (matrix == null) {
                println("FAIL [$tag] chunk ${i + 1}/${chunks.size} would not encode")
                decodeFailed = true
                break
            }
            val text = QrDecode.decode(qrMatrixToImage(matrix))
            if (text == null) {
                println("FAIL [$tag] chunk ${i + 1}/${chunks.size} encoded but did not decode")
                decodeFailed = true
                break
            }
            decoded.append(text)
        }
        if (decodeFailed) {
            failures++
            continue
        }

        if (decoded.toString() != payload) {
            println("FAIL [$tag] round-trip mismatch (${decoded.length} chars back, ${payload.length} in)")
            failures++
            continue
        }

        val bytes = payload.toByteArray(Charsets.UTF_8).size
        println("ok   [$tag] $bytes bytes → ${chunks.size} code(s), round-tripped")
    }

    // Saved PNG names sort into scan order: items zero-padded, an item's
    // first part before its later ones.
    run {
        val items = (1..12).map { i ->
            ExportItem(json = "{\"n\":\"" + "z".repeat(if (i == 3) 500 else 10) + "\"}", label = "k$i", fileTag = "F$i")
        }
        val pages = QrChunks.itemPages(items, QrDensity.STANDARD.maxBytes)
        val names = qrFileNames(pages, "keys")
        val sortedBack = names.sorted()
        val expected3 = listOf("keys_03_F3.png", "keys_03_F3_p2.png")
        when {
            sortedBack != names -> { println("FAIL [file names] not in scan order when sorted: $names"); failures++ }
            !names.containsAll(expected3) -> { println("FAIL [file names] split item named ${names.filter { "_03_" in it }}"); failures++ }
            names.toSet().size != names.size -> { println("FAIL [file names] duplicates"); failures++ }
            else -> println("ok   [file names] ${names.size} codes, sorted order = scan order")
        }
    }

    // Empty input yields no codes at all rather than an empty QR — the
    // dialog leans on this to stay off screen for a blank field.
    if (QrChunks.split("").isNotEmpty()) {
        println("FAIL [empty] expected no chunks")
        failures++
    } else {
        println("ok   [empty] no codes")
    }

    renderLayout(File("build/qr-make-smoke.png"))
    renderItemsLayout(File("build/qr-make-items-smoke.png"))

    if (failures > 0) {
        println("\n$failures check(s) failed")
        kotlin.system.exitProcess(1)
    }
    println("\nAll QR make checks passed")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun renderLayout(out: File) {
    val scene = ImageComposeScene(width = 620, height = 940) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                CryptoIoBlock(
                    value = "0".repeat(160),
                    onValueChange = {},
                    label = "Cipher",
                    readOnly = true,
                    enableMakeQr = true,
                    heightDp = 100,
                )
                Spacer(Modifier.height(8.dp))
                CopyableField(label = "FID", value = "FEk41Kqjar45fLDriztUDTUkdki7dBAg5R")
                Spacer(Modifier.height(8.dp))
                // The dialog body itself, on a payload big enough to
                // need splitting, so the pager row is in frame.
                QrShowPanel(
                    text = "{\"txHex\":\"" + "0123456789abcdef".repeat(60) + "\"}",
                    title = "Signed tx",
                    onDismiss = {},
                    initialDensity = QrDensity.STANDARD,
                )
            }
        }
    }
    out.parentFile?.mkdirs()
    try {
        val data = scene.render().encodeToData(EncodedImageFormat.PNG)
            ?: error("PNG encode failed")
        out.writeBytes(data.bytes)
    } finally {
        scene.close()
    }
    println("\nwrote ${out.absolutePath}")
}

/** The export form of the dialog: item label, per-item part line, density row. */
@OptIn(ExperimentalComposeUiApi::class)
private fun renderItemsLayout(out: File) {
    val items = listOf(
        ExportItem("{\"hint\":\"App password cannot be shown\"}", "Password hint"),
        ExportItem("{\"time\":\"2026-12-01 10:00:00\",\"items\":2,\"tClass\":\"Secret\"}", "Backup header"),
        ExportItem("{\"cipher\":\"" + "Q".repeat(560) + "\"}", "银行卡密码 · a long secret title that runs past the width"),
        ExportItem("{\"cipher\":\"" + "R".repeat(120) + "\"}", "Wi-Fi"),
    )
    val scene = ImageComposeScene(width = 480, height = 820) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                QrShowPanel(
                    text = items.joinToString("\n\n") { it.json },
                    title = "Exported secrets",
                    onDismiss = {},
                    items = items,
                    unencrypted = true,
                    initialDensity = QrDensity.STANDARD,
                )
            }
        }
    }
    try {
        val pages = QrChunks.itemPages(items, QrDensity.STANDARD.maxBytes)
        // Show page 1 of item 3 — the split one — by rendering as-is
        // (page 0) is enough to check the header; the split line is
        // covered by the file-name check above.
        val data = scene.render().encodeToData(EncodedImageFormat.PNG) ?: error("PNG encode failed")
        out.writeBytes(data.bytes)
        println("wrote ${out.absolutePath} (${pages.size} codes)")
    } finally {
        scene.close()
    }
}
