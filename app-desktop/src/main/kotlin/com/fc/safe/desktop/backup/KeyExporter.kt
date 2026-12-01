package com.fc.safe.desktop.backup

import com.fc.safe.desktop.DesktopKeyInfo
import com.fc.safe.desktop.i18n.tr
import com.fc.safe.platform.macos.WalletSession
import com.google.gson.GsonBuilder
import core.crypto.Encryptor
import data.fcData.AlgorithmId
import utils.Hex
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale

/**
 * Export mode — mirrors the three radio options in Android's
 * `ExportKeysActivity`. String values are the same so logs line up
 * between the two apps.
 */
enum class ExportMode(val displayName: String) {
    CURRENT_PASSWORD(tr("Current Password")),
    RANDOM_PASSWORD(tr("Random Password")),
    NONE(tr("Don't encrypt")),
}

/**
 * Result of an export operation — the concatenated backup text plus (if
 * any) the random password the user must remember.
 *
 * [items] holds the same JSON objects one by one, so the QR display can
 * start every object on a fresh code. A code then never carries the tail
 * of one item and the head of the next, and losing or misordering one
 * code costs at most the item it belongs to.
 */
data class ExportResult(
    val text: String,
    val randomPassword: String?,
    val items: List<ExportItem> = emptyList(),
)

/**
 * One JSON object of an export, as it goes into its QR code(s).
 *
 * [label] and [fileTag] are display-only and never enter the payload,
 * which stays byte-for-byte what Android and iOS read: [label] names the
 * item under its code, [fileTag] (an FID, never a secret's title) goes
 * into saved PNG names.
 *
 * [withQrCodes] is set only on the [BackupHeader] item: it re-serialises
 * the header with `qrCodes` filled in, a count that depends on the
 * density the user picks when the codes are shown (Android fills it the
 * same way, at QR time).
 */
data class ExportItem(
    val json: String,
    val label: String,
    val fileTag: String? = null,
    val withQrCodes: ((Int) -> String)? = null,
)

/** The [BackupHeader] as an [ExportItem] whose `qrCodes` can be filled in later. */
internal fun headerExportItem(header: BackupHeader, gson: com.google.gson.Gson): ExportItem {
    fun json(qrCodes: Int?): String = gson.toJson(
        BackupHeader().also {
            it.time = header.time
            it.items = header.items
            it.qrCodes = qrCodes
            it.alg = header.alg
            it.tClass = header.tClass
        }
    )
    return ExportItem(
        json = json(header.qrCodes),
        label = tr("Backup header"),
        withQrCodes = { n -> json(n) },
    )
}

/** The [BackupKey] (password hint) as an [ExportItem]. */
internal fun backupKeyExportItem(backupKey: BackupKey, gson: com.google.gson.Gson): ExportItem =
    ExportItem(json = gson.toJson(backupKey), label = tr("Password hint"))

/** "label · FID", or just the FID when the label is blank. */
internal fun fidLabel(label: String?, fid: String?): String =
    listOfNotNull(label?.takeIf { it.isNotBlank() }, fid?.takeIf { it.isNotBlank() })
        .joinToString(" · ")

/**
 * Produces a backup blob byte-for-byte compatible with Android's
 * `BackupKeysActivity.generateExportResult` so the Android app can
 * round-trip our exports.
 *
 * For encrypted modes:
 *   [BackupKey] JSON, [BackupHeader] JSON, then one password-encrypted
 *   [ExportedKeyInfo] JSON per signed key. Watch-only keys are skipped
 *   (parity with Android — nothing secret to back up).
 *
 * For [ExportMode.NONE]:
 *   No header blocks. Each signed key's `prikey` is emitted as hex.
 *
 * Runs decryption + re-encryption per key via [WalletSession] + FC-JDK
 * [Encryptor]; Argon2id is ~500ms/call, so call this off the UI thread.
 */
internal object KeyExporter {

    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    fun export(
        keys: List<DesktopKeyInfo>,
        mode: ExportMode,
        enteredPassword: CharArray?,
    ): ExportResult {
        val signedKeys = keys.filter { !it.prikeyCipher.isNullOrBlank() }
        if (signedKeys.isEmpty()) {
            throw IllegalStateException(
                tr("No signed keys to export — watch-only keys have nothing secret to back up")
            )
        }

        val now = System.currentTimeMillis()
        val timeStr = dateFmt.format(Date(now))
        val header = BackupHeader().apply {
            time = timeStr
            items = signedKeys.size
            tClass = "KeyInfo"
            alg = AlgorithmId.FC_AesGcm256_No1_NrC7.getDisplayName()
        }

        val pwdForKeys: CharArray
        var randomPassword: String? = null
        when (mode) {
            ExportMode.CURRENT_PASSWORD -> {
                requireNotNull(enteredPassword) { tr("Password required for current-password export") }
                require(enteredPassword.isNotEmpty()) { tr("Password is empty") }
                pwdForKeys = enteredPassword
            }
            ExportMode.RANDOM_PASSWORD -> {
                randomPassword = BackupKey.makeRandomPassword()
                pwdForKeys = randomPassword.toCharArray()
            }
            ExportMode.NONE -> {
                pwdForKeys = CharArray(0)
            }
        }

        val items = ArrayList<ExportItem>()
        if (mode != ExportMode.NONE) {
            val backupKey = BackupKey().apply {
                time = timeStr
                // The random password is handed over apart from the export, never inside it.
                hint = when (mode) {
                    ExportMode.RANDOM_PASSWORD -> BackupKey.RANDOM_PASSWORD_HINT
                    else -> BackupKey.APP_PASSWORD_HINT
                }
            }
            items += backupKeyExportItem(backupKey, gson)
            items += headerExportItem(header, gson)
        }

        try {
            for (key in signedKeys) {
                val json = buildKeyJson(key, mode, pwdForKeys) ?: continue
                items += ExportItem(json = json, label = fidLabel(key.label, key.id), fileTag = key.id)
            }
        } finally {
            if (mode == ExportMode.RANDOM_PASSWORD) pwdForKeys.fill(Char.MIN_VALUE)
            // CURRENT_PASSWORD: caller still owns the array; don't wipe theirs.
        }

        return ExportResult(BackupCodec.makeJsonListString(items.map { it.json }), randomPassword, items)
    }

    /**
     * Per-key JSON: decrypt our stored cipher to raw prikey bytes via
     * [WalletSession], then re-encrypt (or hex-encode) under the
     * requested export mode. Matches Android's `addKeyInfoJson`.
     */
    private fun buildKeyJson(
        key: DesktopKeyInfo,
        mode: ExportMode,
        exportPassword: CharArray,
    ): String? {
        val cipher = key.prikeyCipher ?: return null
        val rawPrikey = WalletSession.decryptFromJson(cipher)
        try {
            val export = ExportedKeyInfo().apply {
                id = key.id
                label = key.label
                saveTime = if (key.savedAt > 0) dateFmt.format(Date(key.savedAt)) else null
                // Android nulls pubkey for signed-key export; importer re-derives from prikey.
                pubkey = null
            }
            when (mode) {
                ExportMode.CURRENT_PASSWORD,
                ExportMode.RANDOM_PASSWORD -> {
                    // FC_AesGcm256: AEAD with built-in auth tag. GCM's
                    // 12-byte IV + 16-byte tag means the bundle layout
                    // differs from CBC (no 4-byte sum field), but
                    // fromBundle/decryptBundleByPassword on the Android
                    // side handle both. The BackupHeader.alg marker
                    // matches this choice.
                    val cdb = Encryptor(AlgorithmId.FC_AesGcm256_No1_NrC7)
                        .encryptByPassword(rawPrikey, exportPassword)
                    val base64 = cdb.toBase64()
                        ?: throw IllegalStateException(tr("Failed to encode cipher"))
                    export.prikey = null
                    export.prikeyCipher = base64
                }
                ExportMode.NONE -> {
                    export.prikey = Hex.toHex(rawPrikey)
                    export.prikeyCipher = null
                }
            }
            return gson.toJson(export)
        } finally {
            rawPrikey.fill(0)
        }
    }
}
