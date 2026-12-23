package com.radiome.feature.transceiver.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.radiome.core.protocol.link.Direction
import com.radiome.core.protocol.payload.ContentType
import com.radiome.data.TransferRecord
import com.radiome.data.TransferStatus
import com.radiome.feature.transceiver.Presenters
import java.text.DateFormat
import java.util.Date

@Composable
fun HistoryScreen(
    items: List<TransferRecord>,
    onDelete: (Long) -> Unit,
    onResend: (TransferRecord) -> Unit,
    onSaveImage: (uri: String, bytes: ByteArray) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // Only the id, so the choice survives the process being killed behind the system's file dialog.
    var saving by rememberSaveable { mutableStateOf<Long?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/webp")) { uri ->
        val bytes = items.firstOrNull { it.id == saving }?.payload
        if (uri != null && bytes != null) onSaveImage(uri.toString(), bytes)
        saving = null
    }
    if (items.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Nothing sent or received yet.", style = MaterialTheme.typography.bodyLarge)
        }
        return
    }
    LazyColumn(
        modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items, key = { it.id }) { r ->
            HistoryRow(
                r,
                onDelete = { onDelete(r.id) },
                onResend = { onResend(r) },
                onShareText = { context.shareText(it) },
                onSaveImage = {
                    saving = r.id
                    saver.launch("radiome-%04X.webp".format(r.sessionId))
                },
            )
        }
    }
}

@Composable
private fun HistoryRow(
    r: TransferRecord,
    onDelete: () -> Unit,
    onResend: () -> Unit,
    onShareText: (String) -> Unit,
    onSaveImage: () -> Unit,
) {
    val time = remember(r.updatedAt) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(r.updatedAt)) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val dir = if (r.direction == Direction.OUTGOING) "Sent" else "Received"
                Column(Modifier.weight(1f)) {
                    Text("$dir · ${statusLabel(r.status)}", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "$time · %04X".format(r.sessionId) + (r.profile?.let { " · ${it.lowercase()}" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "Delete") }
            }
            when {
                r.contentType == ContentType.TEXT && r.text != null -> Text(r.text!!, style = MaterialTheme.typography.bodyLarge)
                r.contentType == ContentType.IMAGE_WEBP && r.payload != null ->
                    PayloadImage(r.payload!!, "Image ${r.name}", Modifier.fillMaxWidth().heightIn(max = 240.dp))
                r.payload != null -> Text("${r.payload!!.size} bytes ${r.name}")
                else -> Unit
            }
            if (r.totalChunks > 0) {
                Text(
                    "${r.receivedChunks.takeIf { r.direction == Direction.INCOMING } ?: r.totalChunks}/${r.totalChunks} chunks · " +
                        "FEC fixed ${r.fecCorrectedBytes} B · loss %.1f%% · repairs ${r.repairRounds}".format(r.lossPercent),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row {
                r.text?.let { text -> TextButton(onClick = { onShareText(text) }) { Text("Share") } }
                if (r.contentType == ContentType.IMAGE_WEBP && r.payload != null) TextButton(onClick = onSaveImage) { Text("Save image") }
                if (Presenters.canResend(r)) TextButton(onClick = onResend) { Text("Send again") }
            }
        }
    }
}

private fun Context.shareText(text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(send, null))
}

private fun statusLabel(s: TransferStatus): String = when (s) {
    TransferStatus.SENDING -> "sending"
    TransferStatus.DELIVERED -> "delivered"
    TransferStatus.RECEIVING -> "receiving"
    TransferStatus.INCOMPLETE -> "incomplete"
    TransferStatus.COMPLETE -> "complete"
    TransferStatus.FAILED -> "failed"
    TransferStatus.CANCELLED -> "cancelled"
}
