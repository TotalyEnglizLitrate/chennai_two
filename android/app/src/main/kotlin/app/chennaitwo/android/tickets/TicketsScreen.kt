package app.chennaitwo.android.tickets

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.chennaitwo.api.ActivationRules
import app.chennaitwo.api.BookedJourney
import app.chennaitwo.api.BookedLeg
import app.chennaitwo.data.LegPhase
import app.chennaitwo.data.TicketRules
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.text.DateFormat
import java.util.Date

@Composable
fun TicketsScreen(vm: TicketsViewModel, modifier: Modifier = Modifier) {
    val ui by vm.ui.collectAsState()
    val act by vm.act.collectAsState()
    LaunchedEffect(Unit) { vm.refresh() }

    // A ticket QR is a credential: keep it out of screenshots and the recents thumbnail while this screen is up.
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    Column(modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("My tickets", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { vm.refresh(force = true) }, enabled = !ui.loading) { Text(if (ui.loading) "Loading…" else "Refresh") }
        }
        ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val view = ui.view
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (view != null && view.active.isEmpty()) item { Text("No active tickets. Book one from the Map tab.") }
            items(view?.active.orEmpty(), key = { it.journeyId }) { JourneyCard(it, live = true, vm::startActivation) }
            if (!view?.past.isNullOrEmpty()) {
                item { Text("Past (${view!!.past.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
                items(view!!.past, key = { "p" + it.journeyId }) { JourneyCard(it, live = false, vm::startActivation) }
            }
        }
    }
    act?.let { ActivationDialog(it, vm) }
}

private fun fmt(ms: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

@Composable
private fun JourneyCard(j: BookedJourney, live: Boolean, onActivate: (String, BookedLeg) -> Unit) {
    val now = System.currentTimeMillis()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            j.legs.filter(TicketRules::isBusLeg).forEach { leg ->
                val c = leg.legExtraInfo!!.contents!!
                val phase = TicketRules.phase(leg, now, journeyExpired = !live)
                if (!j.isSingleMode) Text("Leg ${leg.order}", style = MaterialTheme.typography.labelSmall)
                Text(c.routeName.orEmpty(), style = MaterialTheme.typography.titleMedium)
                Text("${c.originStop?.name.orEmpty()} → ${c.destinationStop?.name.orEmpty()}")
                Text("${c.ticketNo.joinToString(", ")} — ${phase.label.ifEmpty { TicketRules.otherLabel(leg) }}")
                val till = TicketRules.validUntil(leg)
                Text("${if (phase == LegPhase.EXPIRED) "Expired" else "Valid till"} ${fmt(till)}", style = MaterialTheme.typography.bodySmall)
                if (phase == LegPhase.NOT_ACTIVATED) {
                    TextButton(onClick = { onActivate(j.journeyId, leg) }) { Text("Activate on a bus") }
                }
            }
            // One QR per journey, only while the ticket is live. Never logged or stored.
            val qr = j.unifiedQR
            if (live && qr != null) {
                val text = remember(qr) { qr.toString() }
                QrCode(text, Modifier.padding(top = 8.dp).align(Alignment.CenterHorizontally).heightIn(max = 260.dp).aspectRatio(1f))
            }
        }
    }
}

@Composable
private fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) {
        runCatching {
            QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 2))
        }.getOrNull()
    }
    if (matrix == null) {
        Text("This ticket's QR couldn't be drawn.")
        return
    }
    // Always black on white for scanners, whatever the theme.
    Canvas(modifier.semantics { contentDescription = "Ticket QR code" }) {
        drawRect(Color.White)
        val cell = size.width / matrix.width
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix.get(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

@Composable
private fun ActivationDialog(s: ActivationUi, vm: TicketsViewModel) {
    val c = s.leg.legExtraInfo?.contents
    if (s.done) {
        AlertDialog(
            onDismissRequest = vm::closeActivation,
            title = { Text("Activated") },
            text = { Text(s.message.orEmpty()) },
            confirmButton = { TextButton(onClick = vm::closeActivation) { Text("OK") } },
        )
        return
    }
    if (s.confirming && s.selected != null) {
        AlertDialog(
            onDismissRequest = vm::backFromConfirm,
            title = { Text("Activate on ${s.selected}?") },
            text = { Text("This uses up the ticket on bus ${s.selected} and can't be undone. Only activate once you're on that bus.") },
            confirmButton = { TextButton(onClick = vm::confirmActivate, enabled = !s.busy) { Text("Activate") } },
            dismissButton = { TextButton(onClick = vm::backFromConfirm) { Text("Back") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = vm::closeActivation,
        title = { Text("Activate · ${c?.routeName.orEmpty()}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = s.query,
                    onValueChange = vm::setQuery,
                    label = { Text("Search buses, e.g. J1181") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (s.loading) Text("Loading running buses…")
                val shown = s.shown
                if (!s.loading && s.options != null && shown.isEmpty() && s.options.candidates.isNotEmpty()) Text("No eligible bus matches “${s.query}”.")
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(shown, key = { it.number }) { cand ->
                        Row(
                            Modifier.fillMaxWidth().selectable(selected = s.selected == cand.number, onClick = { vm.select(cand.number) }).padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = s.selected == cand.number, onClick = null)
                            Column(Modifier.padding(start = 8.dp)) {
                                Text(cand.number, style = MaterialTheme.typography.titleSmall)
                                val note = when {
                                    cand.startsLater -> "starts later"
                                    cand.etaSeconds != null -> "${(cand.etaSeconds!! + 30) / 60} min from your stop"
                                    else -> "running"
                                }
                                Text("${cand.vehicle.serviceTierType.orEmpty().lowercase()} · $note", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                s.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = vm::askConfirm, enabled = s.selected != null && !s.busy) { Text("Activate") } },
        dismissButton = {
            Row {
                TextButton(onClick = vm::reloadOptions, enabled = !s.loading) { Text("Reload") }
                TextButton(onClick = vm::closeActivation) { Text("Cancel") }
            }
        },
    )
}
