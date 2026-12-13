package app.chennaitwo.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.chennaitwo.api.ApiException
import app.chennaitwo.data.AuthRepository
import app.chennaitwo.data.OtpRequestOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LoginUi(
    val phone: String = "",
    val otp: String = "",
    /** True once an OTP is out (the code step is showing). */
    val codeStep: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    /** Seconds left of an `/auth` cooldown; the send button stays disabled while > 0. */
    val cooldownSeconds: Long = 0,
)

class LoginViewModel(private val auth: AuthRepository, private val nowMs: () -> Long = System::currentTimeMillis) : ViewModel() {
    private val _ui = MutableStateFlow(LoginUi())
    val ui: StateFlow<LoginUi> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            auth.state.collect { s ->
                if (s is app.chennaitwo.data.AuthState.AwaitingOtp) _ui.update { it.copy(phone = s.phone, codeStep = true) }
            }
        }
        viewModelScope.launch { trackCooldown() }
    }

    private suspend fun trackCooldown() {
        while (true) {
            val until = auth.blockedUntilMs()
            val left = if (until == null) 0 else ((until - nowMs() + 999) / 1000).coerceAtLeast(0)
            _ui.update { it.copy(cooldownSeconds = left) }
            delay(if (left > 0) 1_000 else 5_000)
        }
    }

    fun onPhone(v: String) = _ui.update { it.copy(phone = v.filter(Char::isDigit).take(10), message = null) }
    fun onOtp(v: String) = _ui.update { it.copy(otp = v.filter(Char::isDigit).take(8), message = null) }

    /** One tap = at most one `/auth`. The button is disabled while busy, so a double tap can't queue a second. */
    fun sendCode() {
        val s = _ui.value
        if (s.busy || s.cooldownSeconds > 0 || s.phone.length != 10) return
        _ui.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val msg = try {
                sendOutcomeMessage(auth.requestOtp(s.phone))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not an API answer (offline, TLS, a bug): show it rather than crash. Never retried automatically.
                "Couldn't send the code: ${e.javaClass.simpleName}${e.message?.let { ": $it" }.orEmpty()}"
            }
            _ui.update { it.copy(busy = false, message = msg) }
        }
    }

    private suspend fun sendOutcomeMessage(outcome: OtpRequestOutcome): String? = when (val r = outcome) {
                is OtpRequestOutcome.Sent -> null
                OtpRequestOutcome.AlreadyPending -> "A code was already sent to this number. Enter it below."
                is OtpRequestOutcome.Blocked -> "Too many attempts. Try again in ${minutes(r.untilMs)}."
                is OtpRequestOutcome.Failed ->
                    if (r.error.isRateLimited) "Too many attempts. Try again in ${minutes(auth.blockedUntilMs() ?: nowMs())}."
                    else "Couldn't send the code: ${r.error.message}"
    }

    fun verify() {
        val s = _ui.value
        if (s.busy || s.otp.length < 4) return
        _ui.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val msg = try {
                auth.verifyOtp(s.otp)
                null
            } catch (e: ApiException) {
                "That code didn't work: ${e.message}"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't verify the code: ${e.javaClass.simpleName}${e.message?.let { ": $it" }.orEmpty()}"
            }
            _ui.update { it.copy(busy = false, message = msg) }
        }
    }

    fun changeNumber() {
        viewModelScope.launch { auth.cancelPendingOtp() }
        _ui.update { LoginUi() }
    }

    private fun minutes(untilMs: Long): String {
        val m = ((untilMs - nowMs()) / 60_000).coerceAtLeast(1)
        return if (m >= 120) "${m / 60} hours" else "$m min"
    }

    companion object {
        fun factory(auth: AuthRepository) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = LoginViewModel(auth) as T
        }
    }
}
