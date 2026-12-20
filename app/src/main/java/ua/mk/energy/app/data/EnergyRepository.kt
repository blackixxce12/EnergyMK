package ua.mk.energy.app.data

import ua.mk.energy.app.core.AddrOptionsEnvelope
import ua.mk.energy.app.core.AddrResolveEnvelope
import ua.mk.energy.app.core.AppJson
import ua.mk.energy.app.core.CompareEnvelope
import ua.mk.energy.app.core.Envelope
import ua.mk.energy.app.core.RustBridge
import ua.mk.energy.app.core.truncateUtf16Safe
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
            CompareEnvelope(ok = false, error = sanitizeError(t), errorCode = "internal")
        }
    }

    fun addrOptions(level: String, parentId: Long): AddrOptionsEnvelope {
        return try {
            AppJson.decodeFromString(
                AddrOptionsEnvelope.serializer(),
                RustBridge.nativeAddrOptions(cacheDir, level, parentId),
            )
        } catch (t: Throwable) {
            AddrOptionsEnvelope(ok = false, error = sanitizeError(t), errorCode = "internal")
        }
    }

    fun addrResolve(domId: Long): AddrResolveEnvelope {
        return try {
            AppJson.decodeFromString(
                AddrResolveEnvelope.serializer(),
                RustBridge.nativeAddrResolve(cacheDir, domId),
            )
        } catch (t: Throwable) {
            AddrResolveEnvelope(ok = false, error = sanitizeError(t), errorCode = "internal")
        }
    }

    fun version(): String = try {
        RustBridge.nativeVersion()
    } catch (_: Throwable) {
        "unknown"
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
                error = truncateUtf16Safe("$operation: ${sanitizeError(t)}", MAX_ERROR_LENGTH),
                errorCode = "internal",
            )
        }
    }

    private fun sanitizeError(t: Throwable): String {
        if (t is UnsatisfiedLinkError) return "native_library_unavailable"
        val raw = t.message?.takeIf { it.isNotBlank() }
            ?: t.javaClass.simpleName.ifBlank { "internal" }
        val cleaned = raw.replace(ABSOLUTE_PATH_REGEX, "<path>").trim().ifBlank { "internal" }
        return truncateUtf16Safe(cleaned, MAX_ERROR_LENGTH)
    }

    private companion object {
        const val MAX_ERROR_LENGTH = 240
        val ABSOLUTE_PATH_REGEX =
            Regex("""(?:^|(?<=[\s"'(:=]))/(?:[A-Za-z0-9._~+@=-]+/)+[A-Za-z0-9._~+@=-]*""")
    }
}
