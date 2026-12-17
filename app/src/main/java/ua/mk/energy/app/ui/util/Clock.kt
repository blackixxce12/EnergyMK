package ua.mk.energy.app.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay

/**
 * A ticking Kyiv clock. Keep the tick interval local to the smallest composable
 * that needs it: the hero card ticks every second, slot-dependent UI every 30 s.
 */
@Composable
fun rememberKyivNow(intervalMs: Long = 1000L): State<KyivTime.Now> =
    produceState(initialValue = KyivTime.now(), key1 = intervalMs) {
        while (true) {
            val nowMs = System.currentTimeMillis()
            value = KyivTime.now(nowMs)
            // Align ticks to wall-clock boundaries (whole seconds, or 30-second
            // boundaries for the coarse 30 s clock) so slot edges flip on time.
            val step = intervalMs.coerceAtLeast(1000L)
            delay((step - nowMs % step).coerceAtLeast(50L))
        }
    }
