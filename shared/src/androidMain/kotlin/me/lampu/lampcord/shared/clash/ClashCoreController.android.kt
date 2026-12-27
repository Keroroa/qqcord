package me.lampu.lampcord.shared.clash

import android.os.Build
import android.util.Base64
import me.lampu.lampcord.shared.api.DynamicProxyRouter
import me.lampu.lampcord.shared.utils.AndroidContextProvider
import me.lampu.lampcord.shared.utils.Logging
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.util.Collections
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

object ClashServiceHooks {
    @Volatile
    var onStartService: ((nodeLabel: String) -> Unit)? = null

    @Volatile
    var onStopService: (() -> Unit)? = null

    @Volatile
    var onUpdateNode: ((nodeLabel: String) -> Unit)? = null
}

actual object ClashCoreController {
    actual val isSupported: Boolean = true

    @Volatile
    private var process: Process? = null

    @Volatile
    private var _secret: String = UUID.randomUUID().toString().replace("-", "").take(20)

    private val logRing: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private const val MAX_LOGS = 160

    actual val controllerSecret: String
        get() = _secret

    actual val isRunning: Boolean
        get() = process?.let { isProcessAliveCompat(it) } == true

    private fun isProcessAliveCompat(proc: Process): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            proc.isAlive
        } else {
            try {
                proc.exitValue()
                false
            } catch (_: IllegalThreadStateException) {
                true
            }
        }
    }

    private fun workDir(): File {
        val dir = File(AndroidContextProvider.applicationContext.filesDir, "mihomo")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun providerFile(): File {
        val dir = File(workDir(), "providers")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "sub.yaml")
    }

    private fun configFile(): File = File(workDir(), "config.yaml")

    private fun binaryFile(): File {
        val nativeDir = AndroidContextProvider.applicationContext.applicationInfo.nativeLibraryDir
        return File(nativeDir, "libmihomo.so")
    }

    /**
     * Copies bundled `assets/mihomo/Country.mmdb` into mihomo's working directory (both Country.mmdb and country.mmdb)
     * so mihomo never tries to download GeoIP databases from GitHub on first startup in Mainland China.
     */
    private fun ensureBundledMmdb(dir: File) {
        val targets = listOf(File(dir, "Country.mmdb"), File(dir, "country.mmdb"))
        val needsCopy = targets.any { !it.exists() || it.length() < 100_000L }
        if (!needsCopy) return
        runCatching {
            val bytes = AndroidContextProvider.applicationContext.assets
                .open("mihomo/Country.mmdb")
                .use { it.readBytes() }
            if (bytes.size > 100_000) {
                targets.forEach { target ->
                    if (!target.exists() || target.length() < 100_000L) {
                        target.writeBytes(bytes)
                    }
                }
                appendLog("[QQCord] Installed bundled Country.mmdb (${bytes.size / 1024} KB)")
            }
        }.onFailure { err ->
            appendLog("[QQCord] Bundled MMDB copy skipped: ${err.message}")
        }
    }

    /**
     * Exports Android's live system CA store (including Android 14+ Conscrypt APEX `/apex/com.android.conscrypt/cacerts`)
     * into a standard PEM bundle so the standalone Go `mihomo` binary verifies TLS certs cleanly on all Android versions.
     */
    private fun ensureAndroidCaBundle(dir: File): File? {
        val outFile = File(dir, "cacert.pem")
        return runCatching {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            val x509 = tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
                ?: return null
            val issuers = x509.acceptedIssuers
            if (issuers.isNullOrEmpty()) return null

            val sb = StringBuilder(issuers.size * 1500)
            var count = 0
            for (cert in issuers) {
                val b64 = Base64.encodeToString(cert.encoded, Base64.NO_WRAP)
                sb.append("-----BEGIN CERTIFICATE-----\n")
                var i = 0
                while (i < b64.length) {
                    val end = (i + 64).coerceAtMost(b64.length)
                    sb.append(b64, i, end).append('\n')
                    i = end
                }
                sb.append("-----END CERTIFICATE-----\n")
                count++
            }
            outFile.writeText(sb.toString(), Charsets.UTF_8)
            appendLog("[QQCord] Exported $count Android system CAs to cacert.pem")
            outFile
        }.onFailure { err ->
            appendLog("[QQCord] CA bundle export skipped: ${err.message}")
        }.getOrNull()
    }

    actual fun appendLog(line: String) {
        synchronized(logRing) {
            logRing.add(line)
            while (logRing.size > MAX_LOGS) {
                logRing.removeAt(0)
            }
        }
    }

    actual fun hasSavedSubscription(): Boolean {
        val f = providerFile()
        return f.exists() && f.length() > 8L
    }

    private fun providerBackupFile(): File = File(providerFile().parentFile, "sub.yaml.bak")

    private fun findAvailableLocalPort(preferred: Int, excluded: Int = -1): Int {
        if (preferred != excluded && isLocalPortAvailable(preferred)) return preferred
        return runCatching {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { sock ->
                val p = sock.localPort
                if (p != excluded) p else preferred
            }
        }.getOrDefault(preferred)
    }

    private fun isLocalPortAvailable(port: Int): Boolean = runCatching {
        ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).use { true }
    }.getOrDefault(false)

    actual fun saveSubscriptionPayload(rawContent: String): Result<Unit> = runCatching {
        val trimmed = rawContent.removePrefix("\uFEFF").trim()
        require(trimmed.isNotEmpty()) { "订阅内容为空" }
        val target = providerFile()
        if (target.exists() && target.length() > 8L) {
            runCatching { target.copyTo(providerBackupFile(), overwrite = true) }
        }
        target.writeText(trimmed, Charsets.UTF_8)
        appendLog("[QQCord] Saved subscription (${trimmed.length} bytes)")
    }

    actual fun restoreSubscriptionBackup(): Boolean {
        val bak = providerBackupFile()
        if (!bak.exists() || bak.length() <= 8L) return false
        return runCatching {
            bak.copyTo(providerFile(), overwrite = true)
            appendLog("[QQCord] Restored previous working subscription backup")
            true
        }.getOrDefault(false)
    }

    actual fun start(mixedPort: Int, controllerPort: Int, skipCertVerify: Boolean): Result<Unit> = runCatching {
        stop()

        val bin = binaryFile()
        if (!bin.exists()) {
            throw IllegalStateException("未找到内置 Clash 内核文件 (${bin.absolutePath})，请确认使用完整安装包。")
        }
        if (!bin.canExecute()) {
            bin.setExecutable(true, false)
        }
        if (!hasSavedSubscription()) {
            throw IllegalStateException("请先导入有效的 Clash 订阅链接或节点配置。")
        }

        val dir = workDir()
        ensureBundledMmdb(dir)
        val caBundle = ensureAndroidCaBundle(dir)

        val actualMixedPort = findAvailableLocalPort(mixedPort)
        val actualControllerPort = findAvailableLocalPort(controllerPort, excluded = actualMixedPort)
        DynamicProxyRouter.clashMixedPort = actualMixedPort
        DynamicProxyRouter.clashControllerPort = actualControllerPort

        _secret = UUID.randomUUID().toString().replace("-", "").take(20)
        val yaml = buildMihomoConfigYaml(
            mixedPort = actualMixedPort,
            controllerPort = actualControllerPort,
            secret = _secret,
            skipCertVerify = skipCertVerify
        )
        val cfg = configFile()
        cfg.writeText(yaml, Charsets.UTF_8)

        appendLog("[QQCord] Starting mihomo on 127.0.0.1:$actualMixedPort (ctrl :$actualControllerPort, skipCertVerify=$skipCertVerify)")
        val pb = ProcessBuilder(
            bin.absolutePath,
            "-d", dir.absolutePath,
            "-f", cfg.absolutePath
        ).apply {
            directory(dir)
            redirectErrorStream(true)
            val env = environment()
            env["SAFE_PATHS"] = dir.absolutePath
            env["HOME"] = dir.absolutePath
            env["TMPDIR"] = dir.absolutePath
            if (caBundle != null && caBundle.exists()) {
                env["SSL_CERT_FILE"] = caBundle.absolutePath
            }
            val apexCacerts = File("/apex/com.android.conscrypt/cacerts")
            val legacyCacerts = File("/system/etc/security/cacerts")
            when {
                apexCacerts.isDirectory -> env["SSL_CERT_DIR"] = apexCacerts.absolutePath
                legacyCacerts.isDirectory -> env["SSL_CERT_DIR"] = legacyCacerts.absolutePath
            }
        }

        val proc = pb.start()
        process = proc
        runCatching { ClashServiceHooks.onStartService?.invoke("连接中...") }

        thread(start = true, isDaemon = true, name = "mihomo-log-reader") {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val l = line ?: continue
                        appendLog(l)
                        Logging.d("Mihomo", l)
                    }
                }
            } catch (_: Exception) {
            }
            val exitCode = runCatching { proc.waitFor() }.getOrDefault(-1)
            // Only treat as unexpected crash if this process is still the active one (not stopped intentionally)
            if (process === proc) {
                process = null
                DynamicProxyRouter.clashEnabled = false
                DynamicProxyRouter.evictConnections()
                appendLog("[QQCord] mihomo exited unexpectedly (code=$exitCode)")
                runCatching { ClashServiceHooks.onStopService?.invoke() }
                runCatching { DynamicProxyRouter.onCoreUnexpectedExit?.invoke(exitCode) }
            }
        }
    }

    actual fun stop() {
        val current = process
        process = null
        if (current != null) {
            runCatching {
                current.destroy()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    if (!current.waitFor(1000, TimeUnit.MILLISECONDS)) {
                        current.destroyForcibly()
                        current.waitFor(500, TimeUnit.MILLISECONDS)
                    }
                } else {
                    val deadline = System.currentTimeMillis() + 1000L
                    while (isProcessAliveCompat(current) && System.currentTimeMillis() < deadline) {
                        Thread.sleep(50)
                    }
                    if (isProcessAliveCompat(current)) {
                        current.destroy()
                    }
                }
            }
            appendLog("[QQCord] Stopped mihomo core")
        }
        runCatching { ClashServiceHooks.onStopService?.invoke() }
    }

    actual fun updateNotificationNode(nodeName: String) {
        if (isRunning) {
            runCatching { ClashServiceHooks.onUpdateNode?.invoke(nodeName) }
        }
    }

    actual fun recentLogs(): List<String> = synchronized(logRing) { logRing.toList() }
}
