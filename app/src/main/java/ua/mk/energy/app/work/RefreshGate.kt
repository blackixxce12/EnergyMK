package ua.mk.energy.app.work

import kotlinx.coroutines.sync.Mutex

/**
 * Process-wide gate serialising network schedule refreshes between the
 * foreground ViewModel and background workers, so a slower background fetch
 * cannot overwrite or evaluate a newer foreground snapshot (and vice versa).
 */
object RefreshGate {
    val mutex: Mutex = Mutex()
}
