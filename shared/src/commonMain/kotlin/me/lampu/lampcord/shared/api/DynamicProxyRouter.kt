package me.lampu.lampcord.shared.api

import kotlin.concurrent.Volatile

/**
 * Runtime proxy state read dynamically by OkHttp's ProxySelector on every new connection,
 * allowing built-in Clash acceleration to toggle on/off immediately without restarting the app.
 */
object DynamicProxyRouter {
    @Volatile
    var clashEnabled: Boolean = false

    @Volatile
    var clashMixedPort: Int = 17890

    @Volatile
    var clashControllerPort: Int = 19090

    @Volatile
    var onEvictConnections: (() -> Unit)? = null

    @Volatile
    var onCoreUnexpectedExit: ((exitCode: Int) -> Unit)? = null

    fun evictConnections() {
        runCatching { onEvictConnections?.invoke() }
    }
}
