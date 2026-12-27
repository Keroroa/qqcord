package me.lampu.lampcord.shared.clash

actual object ClashCoreController {
    actual val isSupported: Boolean = false
    actual val isRunning: Boolean = false
    actual val controllerSecret: String = ""
    actual fun hasSavedSubscription(): Boolean = false
    actual fun saveSubscriptionPayload(rawContent: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("内置 Clash 加速仅支持 Android 端"))
    actual fun restoreSubscriptionBackup(): Boolean = false
    actual fun start(mixedPort: Int, controllerPort: Int, skipCertVerify: Boolean): Result<Unit> =
        Result.failure(UnsupportedOperationException("内置 Clash 加速仅支持 Android 端"))
    actual fun stop() = Unit
    actual fun updateNotificationNode(nodeName: String) = Unit
    actual fun appendLog(line: String) = Unit
    actual fun recentLogs(): List<String> = emptyList()
}
