package app.chennaitwo.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val SITE = "https://engliz.dev"
private const val SOURCE = "https://github.com/TotalyEnglizLitrate/chennai_two"

private val DISCLAIMERS = listOf(
    "Unofficial. Not affiliated with, endorsed by or supported by CUMTA, MTC or the makers of Chennai One. The names and branding belong to their owners.",
    "It talks to the Chennai One backend through a reverse-engineered API, which can change or stop working at any time.",
    "Booking charges real money to your Chennai One account. Check the fare before you pay; payment happens on the official hosted page.",
    "Train (MRTS/suburban) tickets and taxi or auto rides can't be booked here.",
    "Live bus positions and arrival times come from the backend and can be late or wrong.",
    "\"Search places\" sends the text you typed, and nothing else, to OpenStreetMap's Nominatim service, only when you ask for it.",
    "If you turn on update checks (off by default), the app asks GitHub for the latest release when it starts. Nothing about you or your device is sent.",
    "Provided as is, with no warranty, under the MIT licence.",
)

/** Credit, source, licence and disclaimers (the website's About dialog), as a full-width screen of its own. */
@Composable
fun AboutScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val t = LocalTokens.current
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().background(t.bg)) {
        Row(Modifier.fillMaxWidth().background(t.brand).statusBarsPadding().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹", Modifier.clickable(onClick = onClose).padding(horizontal = 14.dp, vertical = 4.dp), fontSize = 28.sp)
            Text("About", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Chennai Two" + if (version.isNotEmpty()) "  v$version" else "", style = MaterialTheme.typography.titleLarge)
            Text("An unofficial, fast client for the Chennai One transit app.", fontSize = 15.sp)
            Row2("Made by") { LinkButton("engliz.dev", { uri.openUri(SITE) }) }
            Row2("Source") { LinkButton("github.com/TotalyEnglizLitrate/chennai_two", { uri.openUri(SOURCE) }) }
            Row2("Licence") { Text("MIT for the source code. The stop data, API description and branding are excluded; see NOTICE in the repository.", fontSize = 14.sp) }
            Row2("Map") {
                Text("© OpenFreeMap, OpenMapTiles, data from OpenStreetMap contributors.", fontSize = 14.sp)
                LinkButton("openstreetmap.org/copyright", { uri.openUri("https://www.openstreetmap.org/copyright") })
            }
            Text("DISCLAIMERS", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = t.muted, modifier = Modifier.padding(top = 6.dp))
            DISCLAIMERS.forEach { Text("•  $it", fontSize = 14.sp, color = t.inkSoft) }
        }
    }
}

@Composable
private fun Row2(label: String, content: @Composable () -> Unit) {
    Column {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = LocalTokens.current.inkSoft)
        content()
    }
}

