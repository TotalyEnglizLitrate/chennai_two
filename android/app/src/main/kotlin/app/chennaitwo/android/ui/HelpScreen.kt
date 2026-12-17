package app.chennaitwo.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val HELP: List<Pair<String, List<String>>> = listOf(
    "Getting started" to listOf(
        "Browsing the map and its stops needs no account. Searching, live buses, Nearby and tickets use your Chennai One account: log in with your phone number and the code you are sent.",
        "On a phone the menus fill the screen and the map is a drawer: pull the Map handle down to open it (once for half, again for full), push it up to close it. The tabs along the bottom switch between Plan & book, Nearby and My tickets.",
    ),
    "The map" to listOf(
        "The filter strip toggles bus, metro and train stops. The coloured bar under each icon is the colour of that kind of stop.",
        "The locate button shows where you are on the map. It only reads your location while it is on.",
        "Two theme buttons in the header switch light and dark: one for the map alone, one for the whole app.",
        "Tap a stop to use it as From, tap another for To. A third tap starts over.",
    ),
    "Track a bus" to listOf(
        "Type a bus number (19, 7H, 515) or route code and press Track bus. If the number has several variants, choose one.",
        "The route is drawn and its live buses move on the map, refreshed every few seconds. Tap a bus for its details and to show only that bus.",
    ),
    "Find routes between two stops" to listOf(
        "Type stop names in From and To and pick from the list. On the website, choose Bus, Metro or Train first.",
        "Not sure of the stop name? Choose “Search places for …” (or press Enter): the text you typed goes to OpenStreetMap, and the stop nearest to the place you pick is used.",
        "Results list each route in its own colour on the map. Quit search (or Esc on the website, Back on Android) clears the results and brings every stop back.",
    ),
    "Find buses between two map points" to listOf(
        "Press Start (A) or End (B), then tap the map. Drag a pin to adjust it, Clear removes both, and Find buses lists the routes between them. A journey that needs a transfer or a walk is flagged in the results.",
    ),
    "Buy a ticket" to listOf(
        "From a result, choose where to get on and off, the bus type and the number of tickets (up to 4), then Check fare.",
        "Pay and book charges real money to your Chennai One account; the payment happens on the official hosted page. Check the fare first. Train tickets and taxi or auto rides can't be booked here.",
    ),
    "My tickets" to listOf(
        "Active tickets are listed first, with a count on the tab. Past and expired ones are folded away. Refresh reloads the list.",
        "Activating a ticket is explicit and cannot be undone, so you are asked to confirm first.",
        "On a booked ticket, “Track bus” puts that bus on the map.",
    ),
    "Nearby" to listOf(
        "Shows the buses heading to bus stops within 500 m of you, soonest first, refreshed every 30 seconds while the tab is open. It asks for your location when you open it. Under the live buses, a Scheduled list shows timetabled buses that haven't started yet, with the time the timetable gives for that stop. Each bus shows where its route ends; use Going to to keep only the buses heading to one destination. From a route search, the Nearby button on a result (or \u201cShow this route in Nearby\u201d when tracking a bus) switches here showing only that route, and watches the stop you searched from; \u201cShow all\u201d clears it.",
        "Add a stop to watch follows a stop anywhere in the city (up to 5, remembered on this device). It works without location, and Remove stops watching it.",
        "Only the closest few stops are queried, to stay within the server's rate limit. If it rate-limits you, the list pauses for about a minute.",
    ),
    "On the Android app" to listOf(
        "The Android app talks to Chennai One directly and is the recommended way to use Chennai Two.",
        "It can save the Chennai map for offline use (over Wi-Fi) so the map still draws without a connection.",
        "The menu button in the header opens the sidebar: map and app themes, this help, About, and Settings. Turn on \u201cCheck for updates on startup\u201d (off by default) to be told when a newer release is published, or use \u201cCheck for updates now\u201d. You are only pointed at the release page; nothing is installed for you.",
    ),
)

/** What every feature does, as a full-width screen of its own (the website's Help dialog). */
@Composable
fun HelpScreen(onClose: () -> Unit) {
    val t = LocalTokens.current
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().background(t.bg)) {
        Row(Modifier.fillMaxWidth().background(t.brand).statusBarsPadding().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹", Modifier.clickable(onClick = onClose).padding(horizontal = 14.dp, vertical = 4.dp), fontSize = 28.sp)
            Text("Help", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HELP.forEach { (title, items) ->
                Text(title.uppercase(), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = t.muted, modifier = Modifier.padding(top = 8.dp))
                items.forEach { Text("\u2022  $it", fontSize = 14.sp, color = t.inkSoft) }
            }
        }
    }
}
