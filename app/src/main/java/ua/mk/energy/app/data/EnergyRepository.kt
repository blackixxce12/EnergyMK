package ua.mk.energy.app.data

import ua.mk.energy.app.core.AddrOptionsEnvelope
import ua.mk.energy.app.core.AddrResolveEnvelope
import ua.mk.energy.app.core.AppJson
import ua.mk.energy.app.core.CompareEnvelope
import ua.mk.energy.app.core.Envelope
import ua.mk.energy.app.core.RustBridge
import kotlinx.serialization.encodeToString

/**
 * Thin Kotlin facade over the Rust core. Every method is blocking and must be
 * called from an IO dispatcher. Rust returns JSON strings; parsing errors or
 * missing native libraries are converted into structured error envelopes with
 * a stable `error_code` (localized by the UI) and a technical detail string so
 * the UI can show a readable message instead of crashing.
 */
class EnergyRepository(private val cacheDir: String) {

    fun loadCache(): Envelope = guardedEnvelope("load_cache") {
        AppJson.decodeFromString(Envelope.serializer(), RustBridge.nativeLoadCache(cacheDir))
    }

    fun refresh(): Envelope = guardedEnvelope("refresh") {
        AppJson.decodeFromString(Envelope.serializer(), RustBridge.nativeRefresh(cacheDir))
    }

    fun compare(queueIds: List<Long>, dateKey: String, nowMs: Long): CompareEnvelope {
        return try {
            val idsJson = AppJson.encodeToString(queueIds)
            AppJson.decodeFromString(
                CompareEnvelope.serializer(),
                RustBridge.nativeCompare(cacheDir, idsJson, dateKey, nowMs),
            )
        } catch (t: Throwable) {
            CompareEnvelope(ok = false, error = t.message ?: "internal", errorCode = "internal")
        }
    }

    fun addrOptions(level: String, parentId: Long): AddrOptionsEnvelope {
        return try {
            AppJson.decodeFromString(
                AddrOptionsEnvelope.serializer(),
                RustBridge.nativeAddrOptions(cacheDir, level, parentId),
            )
        } catch (t: Throwable) {
            AddrOptionsEnvelope(ok = false, error = t.message ?: "internal", errorCode = "internal")
        }
    }

    fun addrResolve(domId: Long): AddrResolveEnvelope {
        return try {
            AppJson.decodeFromString(
                AddrResolveEnvelope.serializer(),
                RustBridge.nativeAddrResolve(cacheDir, domId),
            )
        } catch (t: Throwable) {
            AddrResolveEnvelope(ok = false, error = t.message ?: "internal", errorCode = "internal")
        }
    }

    fun version(): String = try {
        RustBridge.nativeVersion()
    } catch (_: Throwable) {
        "1.0.0"
    }

    private inline fun guardedEnvelope(operation: String, block: () -> Envelope): Envelope {
        return try {
            block()
        } catch (t: Throwable) {
            Envelope(
                ok = false,
                data = null,
                transport = "none",
                fromCache = false,
                error = "$operation: ${t.message ?: t.javaClass.simpleName}",
                errorCode = "internal",
            )
        }
    }
}
