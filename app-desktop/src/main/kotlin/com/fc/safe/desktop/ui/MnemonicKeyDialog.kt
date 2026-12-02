package com.fc.safe.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.AlertDialog
import androidx.compose.material.Checkbox
import androidx.compose.material.DropdownMenu
import androidx.compose.material.DropdownMenuItem
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedButton
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.fc.safe.desktop.Bip32
import com.fc.safe.desktop.Bip39
import com.fc.safe.desktop.WalletAddresses
import com.fc.safe.desktop.i18n.tr
import core.crypto.KeyTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Ports keys from another wallet's BIP39 mnemonic, as Safe for Android's
 * `ImportMnemonicActivity` and Freer's Mnemonic source do. The user picks the
 * wallet's path, pages through the derived addresses shown the way that
 * wallet showed them (FID, BTC, ETH, DOGE, LTC or TRX), and ticks the ones to
 * keep. [onSubmit] gets each ticked key's 32-byte prikey and label; the phrase
 * itself is never saved.
 */
@Composable
fun MnemonicKeyDialog(
    busy: Boolean,
    error: String?,
    onSubmit: (keys: List<Pair<ByteArray, String?>>) -> Unit,
    onDismiss: () -> Unit,
    /** Pre-fills the phrase box; for the render smoke test. */
    initialPhrase: String = "",
) {
    var phrase by remember { mutableStateOf(initialPhrase) }
    var passphrase by remember { mutableStateOf("") }
    var preset by remember { mutableStateOf(PRESETS.first()) }
    var customTemplate by remember { mutableStateOf("m/44'/0'/0'/0/i") }
    var coin by remember { mutableStateOf(Coin.FID) }
    var start by remember { mutableStateOf(0) }
    var picks by remember { mutableStateOf<List<String>>(emptyList()) }
    var rows by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var pathError by remember { mutableStateOf<String?>(null) }
    var label by remember { mutableStateOf("") }
    var jumpTo by remember { mutableStateOf("") }
    var deriving by remember { mutableStateOf(false) }

    val normalized = Bip39.normalize(phrase)
    val status = phraseStatus(normalized)
    val template = preset.template ?: customTemplate

    // Another phrase or passphrase makes every path a different key: start over.
    fun keyChanged() {
        picks = emptyList()
        start = 0
    }

    LaunchedEffect(normalized, passphrase, template, coin, start, status.valid) {
        pathError = null
        if (!status.valid) { rows = emptyList(); return@LaunchedEffect }
        delay(300) // typing debounce; a newer input cancels this effect
        val result = withContext(Dispatchers.Default) {
            runCatching {
                val seed = Bip39.seed(normalized, passphrase)
                try {
                    (0 until PAGE_SIZE).map { n ->
                        val path = Bip32.path(template, start + n)
                        val prikey = Bip32.privateKey(seed, path)
                        val pubkey = KeyTools.prikeyToPubkey(prikey)
                        prikey.fill(0)
                        Bip32.format(path) to coin.address(pubkey, path)
                    }
                } finally {
                    seed.fill(0)
                }
            }
        }
        result.onSuccess { rows = it }.onFailure { rows = emptyList(); pathError = it.message }
    }

    fun submit() {
        if (!status.valid || picks.isEmpty()) return
        deriving = true
        val chosen = picks
        val base = label.trim()
        val seed = Bip39.seed(normalized, passphrase)
        try {
            onSubmit(chosen.map { path ->
                val name = when {
                    base.isEmpty() -> path
                    chosen.size == 1 -> base
                    else -> "$base $path"
                }
                Bip32.privateKey(seed, Bip32.parsePath(path)) to name
            })
        } catch (t: Throwable) {
            pathError = t.message
        } finally {
            seed.fill(0)
            deriving = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(tr("Import mnemonic")) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                ScanTextField(
                    value = phrase,
                    onValueChange = { phrase = it; keyChanged() },
                    label = tr("Mnemonic phrase of 12–24 words"),
                    singleLine = false,
                    maxLines = 5,
                    monospace = true,
                    scanTooltip = tr("Scan phrase"),
                    modifier = Modifier.fillMaxWidth(),
                )
                status.message?.let {
                    Text(it, color = if (status.valid) Color(0xFF2E7D32) else MaterialTheme.colors.error,
                        style = MaterialTheme.typography.caption)
                }
                Spacer(Modifier.height(8.dp))
                PasswordField(
                    value = passphrase,
                    onValueChange = { passphrase = it; keyChanged() },
                    label = tr("BIP39 passphrase (optional)"),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Derivation path"), style = MaterialTheme.typography.subtitle2)
                    Spacer(Modifier.width(8.dp))
                    Choice(preset.title(), PRESETS, { it.title() }) { preset = it; start = 0 }
                }
                if (preset.template == null) {
                    OutlinedTextField(
                        value = customTemplate,
                        onValueChange = { customTemplate = it },
                        label = { Text(tr("Path; i is the address index, e.g. m/44'/60'/i'/0/0")) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.body2.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Show as"), style = MaterialTheme.typography.subtitle2)
                    Spacer(Modifier.width(8.dp))
                    Choice(coin.name, Coin.entries, { it.name }) { coin = it }
                }
                pathError?.let { Text(it, color = MaterialTheme.colors.error, style = MaterialTheme.typography.caption) }

                rows.forEach { (path, address) ->
                    val picked = path in picks
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = picked,
                            enabled = !busy,
                            onCheckedChange = { picks = if (picked) picks - path else picks + path },
                        )
                        Column {
                            CopyableText(address, style = MaterialTheme.typography.body2.copy(fontFamily = FontFamily.Monospace))
                            Text(path, style = MaterialTheme.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colors.onSurface.copy(alpha = 0.6f))
                        }
                    }
                }
                if (rows.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = start > 0, onClick = { start = maxOf(0, start - PAGE_SIZE) }) { Text(tr("Previous page")) }
                        Text("#$start – #${start + PAGE_SIZE - 1}", style = MaterialTheme.typography.body2)
                        TextButton(enabled = start < MAX_START, onClick = { start = minOf(MAX_START, start + PAGE_SIZE) }) { Text(tr("Next page")) }
                        Spacer(Modifier.width(8.dp))
                        OutlinedTextField(
                            value = jumpTo,
                            onValueChange = { v -> jumpTo = v.filter { it.isDigit() }.take(10) },
                            label = { Text(tr("Index")) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(110.dp),
                        )
                        TextButton(enabled = jumpTo.isNotEmpty(), onClick = {
                            start = (jumpTo.toLongOrNull() ?: 0L).coerceIn(0L, MAX_START.toLong()).toInt()
                            jumpTo = ""
                        }) { Text(tr("Go")) }
                    }
                    if (picks.isNotEmpty()) {
                        Text(tr("%s selected", picks.size), color = MaterialTheme.colors.primary,
                            style = MaterialTheme.typography.caption)
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(tr("Label (optional)")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    tr("Safe saves only the private keys of the addresses you tick, not the phrase. Keep your phrase as the backup. Click an address to copy it."),
                    style = MaterialTheme.typography.caption,
                )
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = MaterialTheme.colors.error, style = MaterialTheme.typography.caption)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && !deriving && status.valid && picks.isNotEmpty(),
                onClick = ::submit,
            ) { Text(if (busy) tr("Working…") else tr("Save")) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text(tr("Cancel")) }
        },
        modifier = Modifier.widthIn(min = 600.dp).padding(8.dp),
    )
}

private const val PAGE_SIZE = 10
/** The last page still keeps every index below 2^31. */
private const val MAX_START = Int.MAX_VALUE - PAGE_SIZE + 1

private class Preset(val name: () -> String, val template: String?) {
    fun title() = template?.let { "${name()}  $it" } ?: name()
}

private val PRESETS = listOf(
    Preset({ tr("Bitcoin") }, "m/44'/0'/0'/0/i"),
    Preset({ tr("Bitcoin SegWit 3…") }, "m/49'/0'/0'/0/i"),
    Preset({ tr("Bitcoin SegWit bc1…") }, "m/84'/0'/0'/0/i"),
    Preset({ tr("Bitcoin Cash") }, "m/44'/145'/0'/0/i"),
    Preset({ tr("Ethereum") }, "m/44'/60'/0'/0/i"),
    Preset({ tr("Dogecoin") }, "m/44'/3'/0'/0/i"),
    Preset({ tr("Litecoin") }, "m/44'/2'/0'/0/i"),
    Preset({ tr("TRON") }, "m/44'/195'/0'/0/i"),
    Preset({ tr("Custom path") }, null),
)

/** How a derived key is shown: as the address the user's old wallet showed. */
private enum class Coin {
    FID, BTC, ETH, DOGE, LTC, TRX;

    fun address(pubkey33: ByteArray, path: IntArray): String = when (this) {
        FID -> WalletAddresses.fid(pubkey33)
        // The Bitcoin address type follows the path's purpose level.
        BTC -> when (path.firstOrNull()) {
            84 or Bip32.HARDENED -> WalletAddresses.btcP2wpkh(pubkey33)
            49 or Bip32.HARDENED -> WalletAddresses.btcP2shP2wpkh(pubkey33)
            else -> WalletAddresses.btcP2pkh(pubkey33)
        }
        ETH -> WalletAddresses.eth(pubkey33)
        DOGE -> WalletAddresses.doge(pubkey33)
        LTC -> WalletAddresses.ltc(pubkey33)
        TRX -> WalletAddresses.trx(pubkey33)
    }
}

private class PhraseStatus(val valid: Boolean, val message: String?)

private fun phraseStatus(normalized: String): PhraseStatus {
    if (normalized.isEmpty()) return PhraseStatus(false, null)
    return try {
        Bip39.entropy(normalized)
        PhraseStatus(true, tr("Valid %s-word phrase. Tick the addresses to import.", normalized.split(" ").size))
    } catch (f: Bip39.Failure) {
        PhraseStatus(false, when (f.kind) {
            Bip39.Failure.Kind.UNKNOWN_WORD -> tr("Not a BIP39 word: %s", f.detail)
            Bip39.Failure.Kind.WORD_COUNT -> tr("%s words; a phrase has 12, 15, 18, 21 or 24", f.detail)
            Bip39.Failure.Kind.CHECKSUM -> tr("Checksum fails: a word is wrong or out of order")
            Bip39.Failure.Kind.EMPTY -> null
        })
    }
}

@Composable
private fun <T> Choice(current: String, options: List<T>, title: (T) -> String, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) {
            Text(current, style = MaterialTheme.typography.body2)
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(onClick = { open = false; onSelect(option) }) { Text(title(option)) }
            }
        }
    }
}
