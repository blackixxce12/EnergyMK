package ua.mk.energy.app.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/**
 * A ticking Kyiv clock. Keep the tick interval local to the smallest composable
 * that needs it: the hero card ticks every second, slot-dependent UI every 30 s.
 */
@Composable
fun rememberKyivNow(intervalMs: Long = 1000L): State<KyivTime.Now> {
    val lifecycleOwner = LocalLifecycleOwner.current
    return produceState(initialValue = KyivTime.now(), key1 = intervalMs, key2 = lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val step = intervalMs.coerceAtLeast(1000L)
            while (true) {
                val nowMs = System.currentTimeMillis()
                value = KyivTime.now(nowMs)
                // Align ticks to wall-clock boundaries (whole seconds, or 30-second
                // boundaries for the coarse 30 s clock) so slot edges flip on time.
                delay((step - nowMs % step).coerceAtLeast(50L))
            }
        }
    }
}
