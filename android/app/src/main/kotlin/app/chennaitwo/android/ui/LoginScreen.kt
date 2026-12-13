package app.chennaitwo.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The website's login popup, as a screen: brand header, +91 field, then the code step. */
@Composable
fun LoginScreen(vm: LoginViewModel) {
    val ui by vm.ui.collectAsState()
    val t = LocalTokens.current
    var showAbout by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (showAbout) { AboutScreen { showAbout = false }; return }
    Column(Modifier.fillMaxSize().background(t.bg)) {
        Row(
            Modifier.fillMaxWidth().background(t.brand).statusBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            BrandMark()
            Text("Chennai Two", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp))
            LinkButton("About", { showAbout = true })
        }
        Box(Modifier.fillMaxSize().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp), Alignment.TopCenter) {
            Section(null, Modifier.widthIn(max = 420.dp).padding(top = 24.dp)) {
                Text("Log in", style = MaterialTheme.typography.titleLarge)
                Hint("Use the mobile number of your Chennai One account. We'll text you a one-time code.")
                if (!ui.codeStep) {
                    Field(
                        label = "Mobile number",
                        value = ui.phone,
                        onChange = vm::onPhone,
                        prefix = "+91",
                        placeholder = "10-digit number",
                        keyboard = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    )
                    PrimaryButton(
                        if (ui.cooldownSeconds > 0) "Try again in ${ui.cooldownSeconds / 60}:${"%02d".format(ui.cooldownSeconds % 60)}" else "Send code",
                        onClick = vm::sendCode,
                        enabled = !ui.busy && ui.cooldownSeconds == 0L && ui.phone.length == 10,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Field(
                        label = "Enter the code we sent you",
                        value = ui.otp,
                        onChange = vm::onOtp,
                        placeholder = "Code",
                        keyboard = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    )
                    PrimaryButton("Verify and log in", onClick = vm::verify, enabled = !ui.busy && ui.otp.length >= 4, modifier = Modifier.fillMaxWidth())
                    Box(Modifier.fillMaxWidth(), Alignment.Center) { LinkButton("Use a different number", vm::changeNumber, enabled = !ui.busy) }
                }
                ui.message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

