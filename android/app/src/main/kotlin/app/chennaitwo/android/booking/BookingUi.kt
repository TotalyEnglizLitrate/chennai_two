package app.chennaitwo.android.booking

import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.sp
import app.chennaitwo.android.ui.LocalTokens
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.chennaitwo.api.BusServiceTier
import app.chennaitwo.api.InitiatedLeg
import app.chennaitwo.api.MaxTickets
import app.chennaitwo.api.Money

/** ₹12 or ₹12.50: whole rupees without decimals. */
internal fun inr(amount: Double): String =
    if (amount % 1.0 == 0.0) "₹${amount.toLong()}" else "₹%.2f".format(amount)

internal fun inr(m: Money?): String = m?.let { inr(it.amount) } ?: "—"

/**
 * The booking dialogs and the payment banner. Payment happens on the backend's hosted page in a Custom
 * Tab; the status is polled only while the app is visible, so it resumes on the way back from the browser.
 */
@Composable
fun BookingHost(vm: BookingViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ticket by vm.ticket.collectAsState()
    val journey by vm.journey.collectAsState()
    val pending by vm.pending.collectAsState()
    val banner by vm.banner.collectAsState()

    LaunchedEffect(Unit) {
        vm.openUrl.collect { url -> CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url)) }
    }
    LaunchedEffect(pending) {
        val p = pending ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.watch(p).collect(vm::onWatch) }
    }

    ticket?.let { TicketDialog(it, vm) }
    journey?.let { JourneyDialog(it, vm) }
    banner?.let { b ->
        // The website's #status: accent-tinted, bordered.
        val t = LocalTokens.current
        Row(
            modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(lerp(t.surface, t.accent, 0.14f))
                .border(1.dp, lerp(t.surface, t.accent, 0.45f), RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(b.message, Modifier.weight(1f), fontSize = 13.sp, color = t.inkSoft)
            if (b.finished) TextButton(onClick = vm::dismissBanner) { Text("OK") }
        }
    }
}

@Composable
private fun Stepper(label: String, value: Int, max: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label  ")
        TextButton(onClick = { onChange(value - 1) }, enabled = value > 1) { Text("−") }
        Text("$value")
        TextButton(onClick = { onChange(value + 1) }, enabled = value < max) { Text("+") }
        if (value == max) Text("(max $max)", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun TicketDialog(s: TicketSheet, vm: BookingViewModel) {
    val name = { code: String -> s.stops.firstOrNull { it.code == code }?.name ?: code }
    val fare = s.fare
    if (s.confirming && fare != null) {
        AlertDialog(
            onDismissRequest = vm::backFromConfirm,
            title = { Text("Buy ${fare.quantity} ticket${if (fare.quantity == 1) "" else "s"}") },
            text = {
                Text("${s.route.shortName}: ${name(s.fromCode)} → ${name(s.toCode)}\n${fare.tierName}\nTotal ${inr(fare.total)}\n\nYou'll then be sent to the payment page.")
            },
            confirmButton = { TextButton(onClick = vm::confirmBuy, enabled = !s.busy) { Text("Pay ${inr(fare.total)}") } },
            dismissButton = { TextButton(onClick = vm::backFromConfirm) { Text("Back") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = vm::closeTicket,
        title = { Text("Buy a ticket · ${s.route.shortName}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StopPicker("From", s, s.fromCode, vm::setFrom)
                StopPicker("To", s, s.toCode, vm::setTo)
                Stepper("Tickets", s.quantity, BookingMax, vm::setQuantity)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BusServiceTier.entries.forEach { t ->
                        FilterChip(selected = s.tier == t, onClick = { vm.setTier(t) }, label = { Text(t.label) })
                    }
                }
                fare?.let { Text("${it.tierName}: ${it.quantity} × ${it.categoryName} = ${inr(it.total)}", style = MaterialTheme.typography.titleSmall) }
                s.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            if (fare == null) TextButton(onClick = vm::getFare, enabled = !s.busy) { Text("Get fare") }
            else TextButton(onClick = vm::askToBuy, enabled = !s.busy) { Text("Pay ${inr(fare.total)} and book") }
        },
        dismissButton = { TextButton(onClick = vm::closeTicket) { Text("Close") } },
    )
}

private const val BookingMax = MaxTickets.BUS

@Composable
private fun StopPicker(label: String, s: TicketSheet, selected: String, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall)
        TextButton(onClick = { open = true }) { Text(s.stops.firstOrNull { it.code == selected }?.name ?: selected) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            s.stops.forEach { stop ->
                DropdownMenuItem(text = { Text(stop.name) }, onClick = { open = false; onSelect(stop.code) })
            }
        }
    }
}

private fun legLine(l: InitiatedLeg): String = when {
    // Train legs need a CRIS SDK token only the official app can produce: priced here, skipped when booking.
    l.travelMode == "Subway" -> "Train: ${inr(l.estimatedMaxFare)}, not bookable here (buy it in the Chennai One app)"
    app.chennaitwo.data.BookingRepository.isRide(l.travelMode) -> "${l.travelMode}: not bookable here (book it in the Chennai One app)"
    l.bookingAllowed && !l.legExtraInfo?.contents?.categories.isNullOrEmpty() -> "${l.travelMode}: ${inr(l.estimatedMaxFare)}"
    else -> "${l.travelMode}: no ticket needed"
}

@Composable
private fun JourneyDialog(s: JourneySheet, vm: BookingViewModel) {
    val j = s.journey
    val plan = s.plan
    val perPerson = j?.let {
        val lo = it.estimatedMinFare?.amount
        val hi = it.estimatedMaxFare?.amount
        if (lo == null || hi == null) "—" else if (lo == hi) inr(hi) else "${inr(lo)}–${inr(hi)}"
    }
    val total = if (perPerson == null) "" else if (s.quantity == 1) perPerson else "$perPerson per person × ${s.quantity}"

    if (s.confirming && j != null) {
        AlertDialog(
            onDismissRequest = vm::backFromJourneyConfirm,
            title = { Text("Book this journey (${s.quantity} adult${if (s.quantity == 1) "" else "s"})") },
            text = { Text("${j.legs.joinToString("\n") { legLine(it) }}\n\nTotal $total\n\nYou'll then be sent to the payment page.") },
            confirmButton = { TextButton(onClick = vm::confirmBookJourney, enabled = !s.busy) { Text("Pay and book") } },
            dismissButton = { TextButton(onClick = vm::backFromJourneyConfirm) { Text("Back") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = vm::closeJourney,
        title = { Text("Book journey") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (j == null && s.busy) Text("Pricing journey…")
                j?.let { Text(it.legs.joinToString("\n") { l -> legLine(l) }) }
                if (plan?.bookable == true) {
                    Stepper("Adults", s.quantity, plan.maxQuantity, vm::setJourneyQuantity)
                    Text("Total $total", style = MaterialTheme.typography.titleSmall)
                }
                s.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            if (plan?.bookable == true) TextButton(onClick = vm::askToBookJourney, enabled = !s.busy) { Text("Pay and book") }
        },
        dismissButton = { TextButton(onClick = vm::closeJourney) { Text("Close") } },
    )
}
