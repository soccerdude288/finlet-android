package app.finlet.android

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A typed sign-in on its way: one at a time, and Back calls it off. It ends
 * when it fails or when a session is entered; what that session then loads is
 * no longer part of it.
 */
class SignInAttempt {
    val working = kotlinx.coroutines.flow.MutableStateFlow(false)
    private var current: Any? = null
    private var job: Job? = null

    fun start(scope: kotlinx.coroutines.CoroutineScope, block: suspend () -> Unit) {
        if (working.value) return
        val attempt = Any()
        current = attempt
        working.value = true
        val started = scope.launch {
            try {
                block()
            } finally {
                if (current === attempt) end()
            }
        }
        if (current === attempt) job = started
    }

    fun cancel() {
        val running = job
        end()
        running?.cancel()
    }

    /** Over, without stopping what it started. */
    fun end() {
        current = null
        job = null
        working.value = false
    }
}

fun AppViewModel.submitPassword(password: String) =
    signInAttempt.start(viewModelScope) { session.submitPassword(password) }

fun AppViewModel.signInManually(username: String, password: String) =
    signInAttempt.start(viewModelScope) { session.signIn(username, password) }

fun AppViewModel.cancelPasswordSignIn() {
    signInAttempt.cancel()
    session.cancelPasswordGate()
}

fun AppViewModel.cancelManualSignIn() {
    signInAttempt.cancel()
    session.authError.value = null
}

/** "Check again": asks the server now instead of at the next backoff step. */
fun AppViewModel.checkConnection() {
    if (!checkingConnection.compareAndSet(expect = false, update = true)) return
    viewModelScope.launch {
        try {
            session.checkConnection()
        } finally {
            checkingConnection.value = false
        }
    }
}

/** The picker is up: who may be on it, and whether Quick Connect is offered. */
fun AppViewModel.refreshPicker() {
    viewModelScope.launch {
        if (!session.offline) session.refreshUsers()
        session.refreshQuickConnectAvailability()
    }
}
