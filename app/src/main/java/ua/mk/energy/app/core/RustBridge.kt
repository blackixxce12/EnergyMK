package ua.mk.energy.app.core

/**
 * JNI bridge to the Rust core (`libenergy_core.so`).
 *
 * All methods are blocking (they perform disk/network I/O for the refresh
 * calls), so callers must invoke them from an IO dispatcher.
 */
object RustBridge {
    init {
        System.loadLibrary("energy_core")
    }

    external fun nativeRefresh(cacheDir: String): String
    external fun nativeLoadCache(cacheDir: String): String
    external fun nativeCompare(
        cacheDir: String,
        queueIdsJson: String,
        dateKey: String,
        nowUnixMs: Long,
    ): String

    external fun nativeAddrOptions(cacheDir: String, level: String, parentId: Long): String
    external fun nativeAddrResolve(cacheDir: String, domId: Long): String
    external fun nativeVersion(): String
}
