package com.fc.safe.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Surface
import androidx.compose.material.Text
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fc.safe.desktop.chain.ChainLine
import com.fc.safe.desktop.chain.ChainReview
import com.fc.safe.desktop.i18n.tr

/**
 * The review of a BCH, BTC, DOGE, ETH, USDT or USDC request before it is signed: the
 * chain, the key, each payment on a highlighted card with the whole address, then
 * change, coins spent and fee. Android's `SignTxActivity` for other chains.
 */
@Composable
fun ChainReviewCard(review: ChainReview, modifier: Modifier = Modifier) {
    val secondary = MaterialTheme.colors.onSurface.copy(alpha = 0.6f)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, secondary),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                tr("Chain: %s", review.banner),
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(12.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            FidAvatar(review.key.id ?: "", size = 40.dp)
            Spacer(Modifier.width(10.dp))
            Column {
                Text(review.key.label?.takeIf { it.isNotBlank() } ?: (review.key.id ?: ""), fontWeight = FontWeight.Medium)
                Text(review.key.id ?: "", fontFamily = FontFamily.Monospace, color = secondary, fontSize = 12.sp)
            }
        }
        Column {
            Text(tr("Address"), color = secondary, fontSize = 12.sp)
            SelectionContainer { Text(review.senderAddress, fontFamily = FontFamily.Monospace) }
        }

        Text(tr("Send to:"), fontWeight = FontWeight.Bold)
        review.payments.forEach { PaymentHighlight(it) }
        review.change.forEach {
            Column {
                SelectionContainer { Text(it.address, fontFamily = FontFamily.Monospace, fontSize = 13.sp) }
                Text(tr("%s  (change, back to sender)", it.amount), color = secondary, fontSize = 13.sp)
            }
        }
        review.dataLines.forEach {
            Column {
                Text(tr("Data (OP_RETURN)"), color = secondary, fontSize = 12.sp)
                SelectionContainer { Text(it, fontFamily = FontFamily.Monospace) }
            }
        }
        if (review.spending.isNotEmpty()) {
            Text(tr("Spending cash IDs"), fontWeight = FontWeight.Bold)
            // The amount under its outpoint: a 64-character TxID leaves no room beside it.
            review.spending.forEach {
                Column {
                    SelectionContainer { Text(it.address, fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
                    Text(it.amount)
                }
            }
        }
        review.details.forEach { (label, value) ->
            Row(verticalAlignment = Alignment.Top) {
                Text(label, color = secondary)
                Spacer(Modifier.width(8.dp).weight(1f))
                SelectionContainer { Text(value, textAlign = TextAlign.End) }
            }
        }
    }
}

/**
 * A payment about to be signed: the amount large and the whole address, never shortened,
 * on a highlighted card. Click the address to copy it.
 */
@Composable
private fun PaymentHighlight(payment: ChainLine) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0x2EFFC107), RoundedCornerShape(10.dp))
            .border(2.dp, Color(0xFFFF9800), RoundedCornerShape(10.dp))
            .padding(14.dp),
    ) {
        Text(payment.amount, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            payment.address,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            fontSize = 17.sp,
            modifier = Modifier.clickable {
                clipboard.setText(AnnotatedString(payment.address))
                copied = true
            },
        )
        if (copied) Text(tr("Copied"), color = Color(0xFF2E7D32), fontSize = 12.sp)
    }
}
