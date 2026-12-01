package com.fc.safe.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.Icon
import androidx.compose.material.IconButton
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fc.safe.desktop.backup.ExportItem
import com.fc.safe.desktop.i18n.tr
import com.fc.safe.platform.macos.DesktopAppPaths
import org.slf4j.LoggerFactory
import java.awt.FileDialog
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Properties
import javax.imageio.ImageIO

private val log = LoggerFactory.getLogger("QrMake")

/**
 * How many UTF-8 bytes go into one code. Every QR dialog offers the
 * three, and the last pick is remembered ([QrPrefs]).
 *
 * The reader on every platform joins parts in scan order and never looks
 * at their size, so any density reads back on Android, iOS and here.
 * Fewer bytes give a coarser code an old phone camera can still resolve;
 * more bytes keep a long item on one code, so there are fewer parts to
 * lose or misorder.
 */
enum class QrDensity(val maxBytes: Int) {
    EASY(200),
    STANDARD(400),
    DENSE(800);

    val displayName: String
        get() = when (this) {
            EASY -> tr("Easy")
            STANDARD -> tr("Standard")
            DENSE -> tr("Dense")
        }
}

/**
 * The remembered [QrDensity], in `config/qr.properties` beside the
 * wallet configuration. App-wide: it describes the scanner the user
 * carries, not any one wallet.
 */
object QrPrefs {
    private const val KEY = "density"
    private val file: File
        get() = DesktopAppPaths.configDir.resolve("qr.properties").toFile()

    @Volatile
    private var cached: QrDensity? = null

    var density: QrDensity
        get() = cached ?: load().also { cached = it }
        set(value) {
            cached = value
            runCatching {
                file.parentFile?.mkdirs()
                val props = Properties().apply { setProperty(KEY, value.name) }
                file.outputStream().use { props.store(it, "Safe QR display") }
            }.onFailure { log.warn("QR density not saved: {}", it.message) }
        }

    private fun load(): QrDensity = runCatching {
        val props = Properties()
        file.takeIf { it.isFile }?.inputStream()?.use(props::load)
        props.getProperty(KEY)?.let(QrDensity::valueOf)
    }.getOrNull() ?: QrDensity.STANDARD
}

/**
 * One code on screen. [item] / [itemCount] are null for a plain text
 * split; for an export they place the code in its item, and [part] /
 * [partCount] in the item's own parts.
 */
data class QrPage(
    val text: String,
    val part: Int,
    val partCount: Int,
    val item: Int? = null,
    val itemCount: Int? = null,
    val label: String? = null,
    val fileTag: String? = null,
)

/**
 * Splits a payload across as many QR codes as it takes.
 *
 * This machine is expected to run with no network, so a QR shown on
 * screen is the *only* way a signed tx, a cipher blob or a backup gets
 * to another device. Anything past a few hundred bytes stops being
 * reliably scannable long before it hits the format's hard ceiling — a
 * phone camera at arm's length simply can't resolve the modules.
 *
 * Parts carry no index header — the reader on every platform
 * concatenates them in scan order, which is why the display dialog
 * insists on the running "Code n of N" label. For a backup, [itemPages]
 * starts every item on a fresh code so a lost code costs one item.
 */
object QrChunks {
    /**
     * [text] as one or more chunks of at most [maxBytes] UTF-8 bytes.
     * Empty text yields an empty list.
     *
     * Splits on code point boundaries, never inside one: a surrogate
     * pair (an emoji, a CJK Extension B character) cut in half encodes
     * as replacement bytes and the rejoined payload no longer matches.
     * A 3-byte Chinese character is one code point, so it is never cut.
     */
    fun split(text: String, maxBytes: Int = QrDensity.STANDARD.maxBytes): List<String> {
        if (text.isEmpty()) return emptyList()
        if (text.toByteArray(StandardCharsets.UTF_8).size <= maxBytes) {
            return listOf(text)
        }

        val chunks = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = start
            var bytes = 0
            while (end < text.length) {
                val cp = text.codePointAt(end)
                val cpBytes = utf8Length(cp)
                if (bytes + cpBytes > maxBytes) break
                bytes += cpBytes
                end += Character.charCount(cp)
            }
            // A code point wider than the budget can't happen at these
            // sizes, but never emit an empty chunk and spin forever.
            if (end == start) end = start + Character.charCount(text.codePointAt(start))
            chunks.add(text.substring(start, end))
            start = end
        }
        return chunks
    }

    /** [text] as pages, with no item structure. */
    fun pages(text: String, maxBytes: Int): List<QrPage> {
        val parts = split(text, maxBytes)
        return parts.mapIndexed { i, t -> QrPage(t, part = i, partCount = parts.size) }
    }

    /**
     * An export's [items] as pages, each item starting on its own code.
     *
     * The header item's `qrCodes` is filled with the total, as Android
     * does. Its own length depends on that number, so the count is
     * settled by re-running until it stops changing (once, in practice).
     */
    fun itemPages(items: List<ExportItem>, maxBytes: Int): List<QrPage> {
        fun build(qrCodes: Int?): List<QrPage> = items.flatMapIndexed { i, item ->
            val json = item.withQrCodes?.takeIf { qrCodes != null }?.invoke(qrCodes!!) ?: item.json
            val parts = split(json, maxBytes)
            parts.mapIndexed { p, t ->
                QrPage(
                    text = t,
                    part = p,
                    partCount = parts.size,
                    item = i,
                    itemCount = items.size,
                    label = item.label,
                    fileTag = item.fileTag,
                )
            }
        }

        var pages = build(null)
        if (items.none { it.withQrCodes != null }) return pages
        repeat(4) {
            val next = build(pages.size)
            if (next.size == pages.size) return next
            pages = next
        }
        return pages
    }

    private fun utf8Length(cp: Int): Int = when {
        cp < 0x80 -> 1
        cp < 0x800 -> 2
        cp < 0x10000 -> 3
        else -> 4
    }
}

/**
 * Make-QR affordance: the mirror of [QrScanIconButton]. Any value the
 * user might need to carry to another machine — an address, a FID, a
 * cipher, a signed tx, a backup blob — gets one of these at the end of
 * its field, and clicking it puts the value on screen as a code the
 * other device can scan.
 *
 * Disabled (greyed, not hidden) when [text] is blank, so a result box
 * doesn't reflow the moment it fills in.
 */
@Composable
fun MakeQrIconButton(
    text: String,
    modifier: Modifier = Modifier,
    title: String = tr("QR code"),
    tooltip: String = tr("Show as QR code"),
    enabled: Boolean = true,
    /**
     * Shrinks the button from Material's 48dp touch target to something
     * that fits inline in a dense detail row without doubling its
     * height. There's a mouse here, not a thumb.
     */
    compact: Boolean = false,
) {
    var showing by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        HoverTooltip(tooltip) {
            IconButton(
                enabled = enabled && text.isNotBlank(),
                onClick = { showing = true },
                modifier = if (compact) Modifier.size(28.dp) else Modifier,
            ) {
                Icon(
                    Icons.Filled.QrCode2,
                    contentDescription = tooltip,
                    modifier = if (compact) Modifier.size(18.dp) else Modifier,
                )
            }
        }
    }

    if (showing) {
        QrShowDialog(text = text, title = title, onDismiss = { showing = false })
    }
}

/**
 * Text-button form of [MakeQrIconButton], for dialog action rows that
 * already speak in labels ("Copy JSON", "Done") rather than glyphs.
 */
@Composable
fun ShowQrTextButton(
    text: String,
    title: String = tr("QR code"),
    label: String = tr("Show QR"),
    enabled: Boolean = true,
    /** An export's objects: shown item by item instead of as one split [text]. */
    items: List<ExportItem>? = null,
    /** Base name offered when the codes are saved as PNGs. */
    fileBase: String = "qr",
    /** A plaintext export: warn when an item has to be split. */
    unencrypted: Boolean = false,
) {
    var showing by remember { mutableStateOf(false) }

    TextButton(
        enabled = enabled && text.isNotBlank(),
        onClick = { showing = true },
    ) { Text(label) }

    if (showing) {
        QrShowDialog(
            text = text,
            title = title,
            items = items,
            fileBase = fileBase,
            unencrypted = unencrypted,
            onDismiss = { showing = false },
        )
    }
}

/**
 * Bottom-aligned wrapper for the trailing slot of a *tall* field, for
 * the same reason [QrScanTrailingIcon] exists: Material centres a
 * trailing icon, which strands it halfway down a 260dp box.
 *
 * Only safe where the field's height is bounded.
 */
@Composable
fun MakeQrTrailingIcon(
    text: String,
    title: String = tr("QR code"),
    tooltip: String = tr("Show as QR code"),
    enabled: Boolean = true,
) {
    Column(
        modifier = Modifier.fillMaxHeight(),
        verticalArrangement = Arrangement.Bottom,
    ) {
        MakeQrIconButton(text = text, title = title, tooltip = tooltip, enabled = enabled)
    }
}

/**
 * Displays [text] as one or more QR codes, one at a time, with Prev /
 * Next when it had to be split. With [items] (an export), every item
 * starts on its own code and each code names its item.
 *
 * The code sits on a white plate regardless of app theme — a dark-theme
 * surface behind a QR inverts it and half the scanners on the market
 * won't read that.
 */
@Composable
fun QrShowDialog(
    text: String,
    title: String = tr("QR code"),
    items: List<ExportItem>? = null,
    fileBase: String = "qr",
    unencrypted: Boolean = false,
    onDismiss: () -> Unit,
) {
    // Nothing to show and nothing to dismiss — a blank field shouldn't
    // be able to open an empty window.
    if (text.isEmpty() && items.isNullOrEmpty()) return

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnClickOutside = false,
            dismissOnBackPress = true,
            usePlatformDefaultWidth = false,
        ),
    ) {
        QrShowPanel(
            text = text, title = title, items = items, fileBase = fileBase,
            unencrypted = unencrypted, onDismiss = onDismiss,
        )
    }
}

/**
 * The dialog's contents, split out from the window that hosts them so
 * the layout can be rendered off-screen by `QrMakeSmoke`. A desktop
 * [Dialog] is a real window and never shows up in an `ImageComposeScene`.
 */
@Composable
internal fun QrShowPanel(
    text: String,
    title: String,
    onDismiss: () -> Unit,
    items: List<ExportItem>? = null,
    fileBase: String = "qr",
    /**
     * The export carries no password. An encrypted item that loses a
     * middle code fails its integrity check; a plaintext one can still be
     * valid JSON and import cut short, unnoticed. So say so whenever an
     * item spans codes.
     */
    unencrypted: Boolean = false,
    initialDensity: QrDensity = QrPrefs.density,
) {
    val clipboard = LocalClipboardManager.current
    val itemized = !items.isNullOrEmpty()
    var density by remember { mutableStateOf(initialDensity) }
    val pages = remember(text, items, density) {
        if (itemized) QrChunks.itemPages(items!!, density.maxBytes)
        else QrChunks.pages(text, density.maxBytes)
    }
    var page by remember(text, items) { mutableStateOf(0) }
    var status by remember { mutableStateOf<String?>(null) }

    if (pages.isEmpty()) return
    val index = page.coerceIn(0, pages.lastIndex)
    val current = pages[index]
    // A short value (an FID, a txid) is one code at any density; the
    // picker would only be noise there.
    val densityMatters = itemized ||
        text.toByteArray(StandardCharsets.UTF_8).size > QrDensity.entries.minOf { it.maxBytes }
    val dim = MaterialTheme.colors.onSurface.copy(alpha = 0.6f)

    Surface(
        modifier = Modifier.width(440.dp),
        shape = MaterialTheme.shapes.medium,
        elevation = 8.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = MaterialTheme.typography.h6)

            val summary = when {
                itemized -> tr(
                    "%s items in %s codes. Each item starts on its own code, so a lost code loses only that item.",
                    current.itemCount, pages.size,
                )
                pages.size > 1 -> tr("Split into %s codes — scan them in order.", pages.size)
                else -> null
            }
            summary?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, style = MaterialTheme.typography.caption, color = dim, textAlign = TextAlign.Center)
            }

            if (densityMatters) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Density:"), style = MaterialTheme.typography.caption, color = dim)
                    QrDensity.entries.forEach { d ->
                        val selected = d == density
                        TextButton(
                            onClick = {
                                if (!selected) {
                                    density = d
                                    page = 0
                                    status = null
                                    QrPrefs.density = d
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text(
                                tr("%s (%s B)", d.displayName, d.maxBytes),
                                style = MaterialTheme.typography.caption,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colors.primary else dim,
                            )
                        }
                    }
                }
            }

            if (itemized && unencrypted && pages.any { it.partCount > 1 }) {
                Spacer(Modifier.height(4.dp))
                Text(
                    tr("Not encrypted, and some items span several codes: if a middle code is lost, that item imports cut short without warning. Keep every code, or pick Dense."),
                    style = MaterialTheme.typography.caption,
                    color = MaterialTheme.colors.error,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier.size(320.dp).background(Color.White),
                contentAlignment = Alignment.Center,
            ) {
                QrCode(text = current.text, modifier = Modifier.size(304.dp))
            }

            if (itemized) {
                Spacer(Modifier.height(8.dp))
                Text(
                    tr("Item %s of %s · %s", current.item!! + 1, current.itemCount, current.label ?: ""),
                    style = MaterialTheme.typography.body2,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (current.partCount > 1) {
                    Text(
                        tr("Part %s of %s of this item — scan all its parts, in order.", current.part + 1, current.partCount),
                        style = MaterialTheme.typography.caption,
                        color = MaterialTheme.colors.secondaryVariant,
                    )
                }
            }

            if (pages.size > 1) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = index > 0,
                        onClick = { page = index - 1 },
                    ) { Text(tr("‹ Prev")) }
                    Text(
                        if (itemized) tr("Code %s of %s", index + 1, pages.size)
                        else tr("Part %s of %s", index + 1, pages.size),
                        style = MaterialTheme.typography.body2,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    TextButton(
                        enabled = index < pages.lastIndex,
                        onClick = { page = index + 1 },
                    ) { Text(tr("Next ›")) }
                }
            }

            status?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.caption,
                    color = MaterialTheme.colors.primary,
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(text))
                    status = tr("Text copied")
                }) { Text(tr("Copy text")) }
                TextButton(onClick = {
                    status = saveQrImages(pages, fileBase)
                }) { Text(tr("Save PNG…")) }
                TextButton(onClick = onDismiss) { Text(tr("Close")) }
            }

            // The payload itself, so the value on screen can be
            // read back / checked against the source field without
            // trusting the code alone.
            Spacer(Modifier.height(8.dp))
            Text(
                text = current.text,
                style = MaterialTheme.typography.caption.copy(
                    fontFamily = FontFamily.Monospace,
                ),
                color = dim,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * The file name each page is saved under, given the [base] the user
 * picked. A single code is `base.png`; a plain split is `base_1`..`_N`;
 * an export is `base_03_<FID>.png`, with `_p2`.. on an item's later
 * parts. Item numbers are zero-padded so a sorted folder (and the
 * multi-file pick in the scan menu) reads them back in order.
 */
internal fun qrFileNames(pages: List<QrPage>, base: String): List<String> {
    if (pages.size == 1 && pages[0].item == null) return listOf("$base.png")
    val itemCount = pages.firstNotNullOfOrNull { it.itemCount }
    val width = maxOf(2, (itemCount ?: pages.size).toString().length)
    return pages.mapIndexed { i, p ->
        if (p.item == null) {
            "${base}_${(i + 1).toString().padStart(width, '0')}.png"
        } else {
            buildString {
                append(base).append('_').append((p.item + 1).toString().padStart(width, '0'))
                p.fileTag?.replace(Regex("[^A-Za-z0-9_-]"), "")?.takeIf { it.isNotEmpty() }
                    ?.let { append('_').append(it) }
                if (p.partCount > 1 && p.part > 0) append("_p").append(p.part + 1)
                append(".png")
            }
        }
    }
}

/**
 * Writes every page to disk beside the name the user picks (see
 * [qrFileNames]). Returns a status line for the dialog, or null when the
 * user cancels the save panel.
 */
private fun saveQrImages(pages: List<QrPage>, fileBase: String): String? {
    val dlg = FileDialog(findAwtFrame(), tr("Save QR code"), FileDialog.SAVE).apply {
        file = "$fileBase.png"
    }
    dlg.isVisible = true
    val dir = dlg.directory ?: return null
    val picked = dlg.file ?: return null
    val base = picked.removeSuffix(".png").removeSuffix(".PNG")

    var saved = 0
    val names = qrFileNames(pages, base)
    pages.forEachIndexed { i, p ->
        val matrix = encodeQrMatrix(p.text) ?: return@forEachIndexed
        try {
            ImageIO.write(qrMatrixToImage(matrix), "png", File(dir, names[i]))
            saved++
        } catch (t: Throwable) {
            log.warn("QR save failed ({}): {}", names[i], t.message)
        }
    }
    return when {
        saved == 0 -> tr("Save failed")
        pages.size == 1 -> tr("Saved %s", names[0])
        else -> tr("Saved %s of %s codes", saved, pages.size)
    }
}
