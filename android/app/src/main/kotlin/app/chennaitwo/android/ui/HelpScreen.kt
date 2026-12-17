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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val HELP: List<Pair<String, List<String>>> = listOf(
    "Getting started" to listOf(
        "Browsing the map and its stops needs no account. Searching, live buses, Nearby and tickets use your Chennai One account: log in with your phone number and the code you are sent.",
        "The menus fill the screen and the map is a drawer: pull the Map handle down to open it (once for half, again for full), push it up to close it. The tabs along the bottom switch between Plan & book, Nearby and My tickets. The menu button (top left) opens the sidebar: the themes, this help, About and Settings.",
    ),
    "The map" to listOf(
        "The filter strip toggles bus, metro and train stops. The coloured bar under each icon is the colour of that kind of stop.",
        "The locate button shows where you are on the map. It only reads your location while it is on.",
        "Two theme buttons in the menu switch light and dark: one for the map alone, one for the whole app.",
        "Tap a stop to use it as From, tap another for To. A third tap starts over.",
    ),
    "Track a bus" to listOf(
        "Type a bus number (19, 7H, 515) or route code and press Track bus. If the number has several variants, choose one.",
        "The route is drawn and its live buses move on the map, refreshed every few seconds. Tap a bus for its details and to show only that bus.",
    ),
    "Find routes between two stops" to listOf(
        "Choose Bus, Metro or Train, then type stop names in From and To and pick from the list.",
        "Not sure of the stop name? Choose “Search places for …”: the text you typed goes to OpenStreetMap, and the stop nearest to the place you pick is used.",
        "Results list each route in its own colour on the map. Quit search (or Back) clears the results and brings every stop back.",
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
        "Shows the buses heading to bus stops within 500 m of you, soonest first, refreshed every 30 seconds while the tab is open. It asks for your location when you open it. Under the live buses, a Scheduled list shows timetabled buses that haven't started yet, with the time the timetable gives for that stop.",
        "Each bus shows where its route ends; use Going to to keep only the buses heading to one destination. From a route search, the Nearby button on a result (or “Show this route in Nearby” when tracking a bus) switches here showing only that route, and watches the stop you searched from; “Show all” clears it.",
        "Add a stop to watch follows a stop anywhere in the city (up to 5, remembered on this device). It works without location, and Remove stops watching it.",
        "Only the closest few stops are queried, to stay within the server's rate limit. If it rate-limits you, the list pauses for about a minute.",
    ),
    "This app" to listOf(
        "The Android app talks to Chennai One directly, with no server in between.",
        "It can save the Chennai map for offline use (over Wi-Fi) so the map still draws without a connection.",
        "In the sidebar's Settings, “Check for updates on startup” (off by default) tells you when a newer release is published, and “Check for updates now” looks straight away. You are only pointed at the release page; nothing is installed for you.",
    ),
)

/**
 * What every feature does, as a full-width screen of its own. The website has its own copy (web/src/help.ts,
 * worded for desktop and phones); the shared wording is kept in step by hand.
 */
@Composable
fun HelpScreen(onClose: () -> Unit) {
    val t = LocalTokens.current
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().background(t.bg)) {
        Row(Modifier.fillMaxWidth().background(t.brand).statusBarsPadding().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹", Modifier.clickable(onClick = onClose).padding(horizontal = 14.dp, vertical = 4.dp), fontSize = 28.sp)
            Text("Help", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
        val scroll = rememberScrollState()
        val scope = rememberCoroutineScope()
        // Where each section's heading sits inside the scrolling column, for the contents links.
        val tops = remember { mutableStateMapOf<Int, Int>() }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("CONTENTS", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = t.muted)
            HELP.forEachIndexed { i, (title, _) ->
                Text(
                    "${i + 1}.  $title",
                    Modifier.fillMaxWidth().clickable { tops[i]?.let { y -> scope.launch { scroll.animateScrollTo(y) } } }.padding(vertical = 6.dp),
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            HELP.forEachIndexed { i, (title, items) ->
                Text(
                    title.uppercase(),
                    Modifier.padding(top = 8.dp).onGloballyPositioned { tops[i] = (it.positionInParent().y + scroll.value).roundToInt() },
                    fontSize = 12.sp, fontWeight = FontWeight.Bold, color = t.muted,
                )
                items.forEach { Text("\u2022  $it", fontSize = 14.sp, color = t.inkSoft) }
            }
        }
    }
}
