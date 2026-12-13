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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.chennaitwo.android.ui.Hint
import app.chennaitwo.android.ui.LocalTokens
import app.chennaitwo.android.ui.PlainButton
import app.chennaitwo.android.ui.PrimaryButton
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
fun TicketsPanel(vm: TicketsViewModel, trackedBus: String?, onTrack: (routeCode: String, number: String, on: Boolean) -> Unit) {
    val ui by vm.ui.collectAsState()
    val act by vm.act.collectAsState()
    val t = LocalTokens.current
    LaunchedEffect(Unit) { vm.refresh() }

    // A ticket QR is a credential: keep it out of screenshots and the recents thumbnail while this panel is up.
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("My tickets", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp))
            PlainButton(if (ui.loading) "Loading…" else "Refresh", { vm.refresh(force = true) }, enabled = !ui.loading)
        }
        ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
        val view = ui.view
        if (view != null) {
            GroupTitle("Active" + if (view.active.isNotEmpty()) " (${view.active.size})" else "")
            if (view.active.isEmpty()) Hint("No active tickets. Book one from the Plan & book tab.")
            view.active.forEach { JourneyCard(it, live = true, vm::startActivation, trackedBus, onTrack) }
            if (view.past.isNotEmpty()) {
                var open by rememberSaveable { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Past & expired (${view.past.size})", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = t.inkSoft)
                    Text(if (open) "▴" else "▾", color = t.muted)
                }
                if (open) view.past.forEach { JourneyCard(it, live = false, vm::startActivation, trackedBus, onTrack) }
            }
        } else if (ui.loading) Hint("Loading…")
    }
    act?.let { ActivationDialog(it, vm) }
}

@Composable
private fun GroupTitle(text: String) =
    Text(text.uppercase(), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp, color = LocalTokens.current.muted)

private fun fmt(ms: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

@Composable
private fun JourneyCard(j: BookedJourney, live: Boolean, onActivate: (String, BookedLeg) -> Unit, trackedBus: String?, onTrack: (String, String, Boolean) -> Unit) {
    val t = LocalTokens.current
    val now = System.currentTimeMillis()
    // Live tickets are green-tinted like the website's .ticket; past ones are grey.
    val bg = if (live) lerp(t.surface, t.green, 0.10f) else MaterialTheme.colorScheme.surfaceVariant
    val border = if (live) lerp(t.surface, t.green, 0.45f) else t.border
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(bg).border(1.dp, border, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        val bus = j.legs.filter(TicketRules::isBusLeg)
        bus.forEachIndexed { n, leg ->
            if (n > 0) HorizontalDivider(Modifier.padding(vertical = 6.dp), color = t.muted.copy(alpha = 0.5f))
            val c = leg.legExtraInfo!!.contents!!
            val phase = TicketRules.phase(leg, now, journeyExpired = !live)
            val dim = if (live) Color.Unspecified else t.muted
            if (!j.isSingleMode) Text("Leg ${leg.order}", fontSize = 12.sp, color = t.muted)
            Text(c.routeName.orEmpty(), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = dim)
            Text("${c.originStop?.name.orEmpty()} → ${c.destinationStop?.name.orEmpty()}", fontSize = 13.sp, color = dim)
            Text("${c.ticketNo.joinToString(", ")} — ${phase.label.ifEmpty { TicketRules.otherLabel(leg) }}", fontSize = 13.sp, color = dim)
            Text("${if (phase == LegPhase.EXPIRED) "Expired" else "Valid till"} ${fmt(TicketRules.validUntil(leg))}", fontSize = 12.sp, color = t.muted)
            // An activated ticket knows its bus: offer to follow just that one on the map.
            val fleet = c.fleetNo?.takeIf { live && phase == LegPhase.ACTIVATED && it.isNotBlank() }
            val route = c.routeCode
            if (fleet != null && route != null) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Track bus $fleet", Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    androidx.compose.material3.Switch(checked = trackedBus == fleet, onCheckedChange = { onTrack(route, fleet, it) })
                }
            }
            if (phase == LegPhase.NOT_ACTIVATED) {
                PrimaryButton("Activate on a bus", { onActivate(j.journeyId, leg) }, Modifier.fillMaxWidth().padding(top = 6.dp))
            }
        }
        // One QR per journey, only while the ticket is live. Never logged or stored.
        val qr = j.unifiedQR
        if (live && qr != null) {
            val text = remember(qr) { qr.toString() }
            QrCode(text, Modifier.padding(top = 8.dp).align(Alignment.CenterHorizontally).heightIn(max = 240.dp).aspectRatio(1f))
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
