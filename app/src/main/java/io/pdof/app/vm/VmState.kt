package io.pdof.app.vm

/** What the app is doing, in the order a boot goes through it. */
sealed interface VmState {
    data object Idle : VmState
    data class Preparing(val what: String) : VmState
    data class Booting(val stage: String) : VmState
    data object WaitingDesktop : VmState
    data object Running : VmState
    data object Stopping : VmState
    data class Error(val message: String, val detail: String? = null) : VmState

    val isBusy: Boolean
        get() = this is Preparing || this is Booting || this is WaitingDesktop || this is Stopping

    val label: String
        get() = when (this) {
            Idle -> "Idle"
            is Preparing -> "Preparing: $what"
            is Booting -> "Booting: $stage"
            WaitingDesktop -> "Waiting for the desktop"
            Running -> "Running"
            Stopping -> "Stopping"
            is Error -> "Error: $message"
        }
}
