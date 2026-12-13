package app.chennaitwo.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
fun LoginScreen(vm: LoginViewModel) {
    val ui by vm.ui.collectAsState()
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, androidx.compose.ui.Alignment.CenterVertically),
    ) {
        Text("Chennai Two", style = MaterialTheme.typography.headlineMedium)
        Text("Sign in with your Chennai One number.", style = MaterialTheme.typography.bodyMedium)

        if (!ui.codeStep) {
            OutlinedTextField(
                value = ui.phone,
                onValueChange = vm::onPhone,
                label = { Text("Mobile number") },
                prefix = { Text("+91 ") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = vm::sendCode,
                enabled = !ui.busy && ui.cooldownSeconds == 0L && ui.phone.length == 10,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (ui.cooldownSeconds > 0) "Try again in ${ui.cooldownSeconds / 60}:${"%02d".format(ui.cooldownSeconds % 60)}" else "Send code")
            }
        } else {
            Text("Code sent to +91 ${ui.phone}")
            OutlinedTextField(
                value = ui.otp,
                onValueChange = vm::onOtp,
                label = { Text("Code") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = vm::verify, enabled = !ui.busy && ui.otp.length >= 4, modifier = Modifier.fillMaxWidth()) {
                Text("Sign in")
            }
            TextButton(onClick = vm::changeNumber, enabled = !ui.busy) { Text("Use a different number") }
        }

        ui.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
