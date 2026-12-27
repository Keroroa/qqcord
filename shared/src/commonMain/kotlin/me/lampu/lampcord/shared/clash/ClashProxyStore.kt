package me.lampu.lampcord.shared.clash

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.URLProtocol
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlin.concurrent.Volatile
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.lampu.lampcord.shared.api.DynamicProxyRouter
import me.lampu.lampcord.shared.api.directHttpClientEngine
import me.lampu.lampcord.shared.api.httpClientEngine
import me.lampu.lampcord.shared.state.SettingsStore
import me.lampu.lampcord.shared.utils.getCurrentTimeMillis
import kotlin.math.roundToInt
import kotlin.time.Instant

data class ClashNode(
    val name: String,
    val type: String,
    val delayMs: Int? = null,
    val testing: Boolean = false,
)

object ClashSubscriptionParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val BUILTIN_SKIP_NAMES = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL", "QQCord")
    private val GROUP_TYPES = setOf("Selector", "URLTest", "Fallback", "LoadBalance")

    fun isGroupType(type: String): Boolean = type in GROUP_TYPES

    fun isLikelyHtmlErrorPage(body: String): Boolean {
        val head = body.trimStart().take(300).lowercase()
        return head.startsWith("<!doctype html") || head.startsWith("<html") || head.contains("<title>403") || head.contains("<title>404")
    }

    /**
     * Parses airport `Subscription-Userinfo` response header into a readable Chinese summary.
     * Example: `upload=1073741824; download=5368709120; total=107374182400; expire=1798761600`
     */
    fun parseSubscriptionUserinfo(header: String?): String {
        if (header.isNullOrBlank()) return ""
        val pairs = header.split(';').mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            part.substring(0, idx).trim().lowercase() to part.substring(idx + 1).trim().toLongOrNull()
        }.toMap()

        val used = (pairs["upload"] ?: 0L) + (pairs["download"] ?: 0L)
        val total = pairs["total"] ?: 0L
        val expire = pairs["expire"] ?: 0L

        val segments = mutableListOf<String>()
        if (total > 0L) {
            segments.add("已用 ${formatBytes(used)} / ${formatBytes(total)}")
        } else if (used > 0L) {
            segments.add("已用 ${formatBytes(used)}")
        }
        if (expire > 0L) {
            runCatching {
                val date = Instant.fromEpochSeconds(expire)
                    .toLocalDateTime(TimeZone.currentSystemDefault()).date
                segments.add("到期 ${date.year}-${date.month.number.toString().padStart(2, '0')}-${date.day.toString().padStart(2, '0')}")
            }
        }
        return segments.joinToString(" · ")
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "${bytes}B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return "${(kb * 10).roundToInt() / 10.0}KB"
        val mb = kb / 1024.0
        if (mb < 1024.0) return "${(mb * 10).roundToInt() / 10.0}MB"
        val gb = mb / 1024.0
        return "${(gb * 100).roundToInt() / 100.0}GB"
    }

    /**
     * Parses mihomo `GET /proxies` JSON to extract the active node and all imported nodes in [groupName].
     */
    fun parseProxiesResponse(proxiesJson: String, groupName: String = "QQCord"): Pair<String, List<ClashNode>> {
        val root = json.parseToJsonElement(proxiesJson).jsonObject
        val proxiesMap = root["proxies"]?.jsonObject ?: return "" to emptyList()
        val groupObj = proxiesMap[groupName]?.jsonObject
        val selectedNow = groupObj?.get("now")?.jsonPrimitive?.contentOrNull.orEmpty()
        val allNames = groupObj?.get("all")?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()

        val candidateNames = if (allNames.isNotEmpty()) {
            allNames.filter { it !in BUILTIN_SKIP_NAMES }
        } else {
            proxiesMap.entries
                .filter { (name, el) ->
                    val type = el.jsonObject["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    name !in BUILTIN_SKIP_NAMES &&
                        type !in setOf("Selector", "URLTest", "Fallback", "LoadBalance", "Direct", "Reject", "RejectDrop", "Pass", "Compatible")
                }
                .map { it.key }
        }

        val nodes = candidateNames.distinct().map { nodeName ->
            val info = proxiesMap[nodeName]?.jsonObject
            val type = info?.get("type")?.jsonPrimitive?.contentOrNull ?: "Proxy"
            val lastDelay = info?.get("history")?.jsonArray?.lastOrNull()
                ?.jsonObject?.get("delay")?.jsonPrimitive?.intOrNull
                ?.takeIf { it > 0 }
            ClashNode(
                name = nodeName,
                type = type,
                delayMs = lastDelay
            )
        }
        return selectedNow to nodes
    }

    fun parseDelayResponse(delayJson: String): Int? {
        return runCatching {
            val root = json.parseToJsonElement(delayJson).jsonObject
            root["delay"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
        }.getOrNull()
    }

    /**
     * Parses mihomo `GET /group/{name}/delay` response JSON (map of `nodeName -> delayMs`).
     */
    fun parseGroupDelayResponse(groupDelayJson: String): Map<String, Int> {
        return runCatching {
            val root = json.parseToJsonElement(groupDelayJson).jsonObject
            buildMap {
                root.forEach { (key, el) ->
                    val ms = el.jsonPrimitive.intOrNull
                    if (ms != null && ms > 0) {
                        put(key, ms)
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun extractErrorMessage(body: String): String {
        return runCatching {
            json.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: body.trim().take(120)
    }
}

/**
 * Manages the embedded mihomo (Clash.Meta) proxy core, subscription import, node switching, and latency testing.
 */
class ClashProxyStore(
    private val settingsStore: SettingsStore,
    private val gatewayManager: me.lampu.lampcord.shared.gateway.GatewayManager,
    private val scope: CoroutineScope,
    private val reconnectGateway: (() -> Unit)? = null,
) {
    companion object {
        private const val GROUP_NAME = "QQCord"
        private const val AUTO_GROUP_NAME = "自动择优"
        private const val PRIMARY_DELAY_TEST_URL = "http://www.gstatic.com/generate_204"
        private const val FALLBACK_DELAY_TEST_URL = "http://cp.cloudflare.com/generate_204"
        private const val DELAY_TIMEOUT_MS = 6000
    }

    private val directClient: HttpClient by lazy {
        HttpClient(directHttpClientEngine()) {
            install(HttpTimeout) {
                requestTimeoutMillis = 20_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 20_000
            }
        }
    }

    private val fallbackProxiedClient: HttpClient by lazy {
        HttpClient(httpClientEngine()) {
            install(HttpTimeout) {
                requestTimeoutMillis = 20_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 20_000
            }
        }
    }

    val isSupported: Boolean
        get() = ClashCoreController.isSupported

    var isEnabled by mutableStateOf(false)
        private set

    var isCoreRunning by mutableStateOf(false)
        private set

    var isBusy by mutableStateOf(false)
        private set

    var isTestingAll by mutableStateOf(false)
        private set

    var selectedNode by mutableStateOf(settingsStore.clashSelectedNode)
        private set

    var statusMessage by mutableStateOf<String?>(null)
        private set

    var errorMessage by mutableStateOf<String?>(null)
        private set

    private val coreMutex = Mutex()
    private var crashRestartAttempts = 0
    private var lastCoreStartAtMs = 0L
    @Volatile
    private var coreSessionGen = 0L

    val nodes = mutableStateListOf<ClashNode>()

    val activeNodeDelayMs: Int?
        get() = nodes.firstOrNull { it.name == selectedNode }?.delayMs

    init {
        DynamicProxyRouter.clashMixedPort = settingsStore.clashMixedPort
        DynamicProxyRouter.clashControllerPort = settingsStore.clashControllerPort
        DynamicProxyRouter.onCoreUnexpectedExit = { exitCode ->
            scope.launch(Dispatchers.IO) {
                handleCoreUnexpectedExit(exitCode)
            }
        }
        if (isSupported && settingsStore.clashEnabled && ClashCoreController.hasSavedSubscription()) {
            scope.launch(Dispatchers.IO) {
                withContext(Dispatchers.Main.immediate) { isBusy = true }
                try {
                    startCoreInternal(enableRouting = true)
                } finally {
                    withContext(Dispatchers.Main.immediate) { isBusy = false }
                }
            }
        }
    }

    private suspend fun handleCoreUnexpectedExit(exitCode: Int) {
        val now = getCurrentTimeMillis()
        if (lastCoreStartAtMs > 0L && (now - lastCoreStartAtMs) >= 30_000L) {
            crashRestartAttempts = 0
        }
        val gen = coreSessionGen
        val shouldRetry = settingsStore.clashEnabled && ClashCoreController.hasSavedSubscription() && crashRestartAttempts < 3
        withContext(Dispatchers.Main.immediate) {
            isCoreRunning = false
            isEnabled = false
        }
        if (shouldRetry) {
            crashRestartAttempts++
            val attempt = crashRestartAttempts
            val backoffMs = 1500L * attempt
            withContext(Dispatchers.Main.immediate) {
                statusMessage = "加速内核意外退出 (code=$exitCode)，正在第 $attempt 次自动重启..."
            }
            delay(backoffMs)
            // Re-check user toggle & session generation after backoff so manual disable/restart cancels stale retries
            if (coreSessionGen != gen || !settingsStore.clashEnabled || !ClashCoreController.hasSavedSubscription()) {
                return
            }
            startCoreInternal(enableRouting = true, expectedSessionGen = gen)
        } else {
            withContext(Dispatchers.Main.immediate) {
                errorMessage = "内置加速内核异常退出 (code=$exitCode)，已自动降级为直连以防断网，可手动重新开启"
                statusMessage = null
            }
            reconnectDiscordGateway()
        }
    }

    fun recentLogs(): List<String> = ClashCoreController.recentLogs()

    fun setSkipCertVerify(enabled: Boolean) {
        settingsStore.clashSkipCertVerify = enabled
        if (isSupported && ClashCoreController.isRunning && ClashCoreController.hasSavedSubscription()) {
            coreSessionGen++
            crashRestartAttempts = 0
            scope.launch(Dispatchers.IO) {
                val keepRouting = withContext(Dispatchers.Main.immediate) {
                    isBusy = true
                    statusMessage = "正在应用 TLS 校验设置并重启内核..."
                    isEnabled
                }
                try {
                    startCoreInternal(enableRouting = keepRouting)
                } finally {
                    withContext(Dispatchers.Main.immediate) { isBusy = false }
                }
            }
        }
    }

    fun reconnectDiscordGateway() {
        val delegate = reconnectGateway ?: return
        scope.launch(Dispatchers.IO) {
            delay(150)
            runCatching { delegate() }
        }
    }

    fun setAcceleratorEnabled(enabled: Boolean) {
        if (!isSupported) {
            errorMessage = "内置 Clash 加速仅支持 Android 端"
            return
        }
        coreSessionGen++
        crashRestartAttempts = 0
        scope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main.immediate) { isBusy = true }
            try {
                if (enabled) {
                    if (!ClashCoreController.hasSavedSubscription()) {
                        withContext(Dispatchers.Main.immediate) {
                            errorMessage = "请先填写订阅链接并点击「导入订阅」"
                            isEnabled = false
                            settingsStore.clashEnabled = false
                        }
                        return@launch
                    }
                    startCoreInternal(enableRouting = true)
                } else {
                    coreMutex.withLock {
                        DynamicProxyRouter.clashEnabled = false
                        DynamicProxyRouter.evictConnections()
                        ClashCoreController.stop()
                        withContext(Dispatchers.Main.immediate) {
                            isCoreRunning = false
                            isEnabled = false
                            settingsStore.clashEnabled = false
                            errorMessage = null
                            statusMessage = "已关闭内置节点加速"
                        }
                    }
                    reconnectDiscordGateway()
                }
            } finally {
                withContext(Dispatchers.Main.immediate) { isBusy = false }
            }
        }
    }

    fun importSubscription(rawUrl: String) {
        val url = rawUrl.trim()
        if (url.isBlank() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            errorMessage = "请输入以 http:// 或 https:// 开头的订阅链接"
            return
        }
        if (!isSupported) {
            errorMessage = "内置 Clash 加速仅支持 Android 端"
            return
        }
        settingsStore.clashSubscriptionUrl = url
        coreSessionGen++
        crashRestartAttempts = 0
        scope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main.immediate) {
                isBusy = true
                errorMessage = null
                statusMessage = "正在拉取订阅节点..."
            }
            try {
                val (body, userInfoHeader) = fetchSubscriptionText(url)
                if (body.isBlank() || ClashSubscriptionParser.isLikelyHtmlErrorPage(body)) {
                    throw IllegalStateException("订阅链接返回了无效内容或网页错误，请检查链接是否有效或已过期。")
                }
                ClashCoreController.saveSubscriptionPayload(body).getOrThrow()
                val parsedInfo = ClashSubscriptionParser.parseSubscriptionUserinfo(userInfoHeader)
                withContext(Dispatchers.Main.immediate) {
                    settingsStore.clashSubscriptionInfo = parsedInfo
                    settingsStore.clashLastUpdatedAt = getCurrentTimeMillis()
                    statusMessage = "订阅已下载，正在启动内核解析节点..."
                }
                startCoreInternal(enableRouting = true, rollbackOnFailure = true)
            } catch (e: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    errorMessage = "导入失败：${e.message ?: "请检查网络或订阅链接"}"
                    statusMessage = null
                }
            } finally {
                withContext(Dispatchers.Main.immediate) { isBusy = false }
            }
        }
    }

    fun importRawConfigOrLinks(rawText: String) {
        val trimmed = rawText.trim()
        if (trimmed.isBlank()) {
            errorMessage = "粘贴内容不能为空"
            return
        }
        if (!isSupported) {
            errorMessage = "内置 Clash 加速仅支持 Android 端"
            return
        }
        coreSessionGen++
        crashRestartAttempts = 0
        scope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main.immediate) {
                isBusy = true
                errorMessage = null
                statusMessage = "正在导入自定义节点..."
            }
            try {
                ClashCoreController.saveSubscriptionPayload(trimmed).getOrThrow()
                withContext(Dispatchers.Main.immediate) {
                    settingsStore.clashSubscriptionInfo = "手动导入配置"
                    settingsStore.clashLastUpdatedAt = getCurrentTimeMillis()
                }
                startCoreInternal(enableRouting = true, rollbackOnFailure = true)
            } catch (e: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    errorMessage = "导入失败：${e.message}"
                    statusMessage = null
                }
            } finally {
                withContext(Dispatchers.Main.immediate) { isBusy = false }
            }
        }
    }

    fun refreshNodes() {
        scope.launch(Dispatchers.IO) {
            if (!ClashCoreController.isRunning) {
                if (ClashCoreController.hasSavedSubscription()) {
                    startCoreInternal(enableRouting = settingsStore.clashEnabled)
                }
                return@launch
            }
            runCatching { loadNodesFromController() }
                .onFailure { err ->
                    withContext(Dispatchers.Main.immediate) {
                        errorMessage = "获取节点失败：${err.message}"
                    }
                }
        }
    }

    fun selectNode(nodeName: String) {
        scope.launch(Dispatchers.IO) {
            if (!ClashCoreController.isRunning) {
                withContext(Dispatchers.Main.immediate) {
                    selectedNode = nodeName
                    settingsStore.clashSelectedNode = nodeName
                }
                return@launch
            }
            val ok = switchNodeOnController(nodeName)
            if (ok) {
                DynamicProxyRouter.evictConnections()
                val routingActive = withContext(Dispatchers.Main.immediate) {
                    selectedNode = nodeName
                    settingsStore.clashSelectedNode = nodeName
                    errorMessage = null
                    statusMessage = "已切换节点：$nodeName"
                    isEnabled
                }
                ClashCoreController.updateNotificationNode(nodeName)
                if (routingActive) reconnectDiscordGateway()
            } else {
                withContext(Dispatchers.Main.immediate) {
                    errorMessage = "切换节点失败，请重试"
                }
            }
        }
    }

    fun testNodeDelay(nodeName: String) {
        scope.launch(Dispatchers.IO) {
            if (!ClashCoreController.isRunning) return@launch
            val node = withContext(Dispatchers.Main.immediate) { nodes.firstOrNull { it.name == nodeName } }
            if (node != null && ClashSubscriptionParser.isGroupType(node.type)) {
                updateNodeItem(nodeName) { it.copy(testing = true) }
                val (groupMap, err) = measureGroupDelays(nodeName)
                val best = groupMap.values.minOrNull()
                groupMap.forEach { (childName, ms) ->
                    updateNodeItem(childName) { it.copy(delayMs = ms, testing = false) }
                }
                updateNodeItem(nodeName) { it.copy(delayMs = best ?: -1, testing = false) }
                if (best == null && !err.isNullOrBlank()) {
                    ClashCoreController.appendLog("[Delay] Group '$nodeName' failed: $err")
                }
                return@launch
            }

            updateNodeItem(nodeName) { it.copy(testing = true) }
            val (delayMs, err) = measureNodeDelay(nodeName)
            updateNodeItem(nodeName) { it.copy(delayMs = delayMs ?: -1, testing = false) }
            if (delayMs == null && !err.isNullOrBlank()) {
                ClashCoreController.appendLog("[Delay] '$nodeName' failed: $err")
            }
        }
    }

    fun testAllNodes(selectFastest: Boolean = false) {
        if (isTestingAll) return
        scope.launch(Dispatchers.IO) {
            if (!ClashCoreController.isRunning) {
                withContext(Dispatchers.Main.immediate) { errorMessage = "请先开启加速内核后再测速" }
                return@launch
            }
            val snapshot = withContext(Dispatchers.Main.immediate) { nodes.toList() }
            if (snapshot.isEmpty()) return@launch

            withContext(Dispatchers.Main.immediate) {
                isTestingAll = true
                errorMessage = null
                statusMessage = if (selectFastest) "正在测速并挑选最快节点..." else "正在测试全部节点延迟..."
            }

            val leafNodes = snapshot.filter { !ClashSubscriptionParser.isGroupType(it.type) }
            val groupNodes = snapshot.filter { ClashSubscriptionParser.isGroupType(it.type) }

            snapshot.forEach { n -> updateNodeItem(n.name) { it.copy(testing = true) } }

            var firstError: String? = null
            val validMap = mutableMapOf<String, Int>()
            try {
                var batchSucceeded = false
                // Fast path: ask mihomo's native parallel group delay tester first (same as FlClash/CMFA)
                if (groupNodes.any { it.name == AUTO_GROUP_NAME }) {
                    val (batchDelays, batchErr) = measureGroupDelays(AUTO_GROUP_NAME)
                    if (batchDelays.isNotEmpty()) {
                        batchSucceeded = true
                        validMap.putAll(batchDelays)
                        batchDelays.forEach { (name, ms) ->
                            updateNodeItem(name) { it.copy(delayMs = ms, testing = false) }
                        }
                        // Mark non-responding nodes as timed out directly instead of stalling 12s/node on dead nodes
                        leafNodes.filter { it.name !in validMap }.forEach { dead ->
                            updateNodeItem(dead.name) { it.copy(delayMs = -1, testing = false) }
                        }
                    } else if (!batchErr.isNullOrBlank()) {
                        firstError = batchErr
                        ClashCoreController.appendLog("[Delay] Batch '$AUTO_GROUP_NAME' failed: $batchErr")
                    }
                }

                // Only fall back to individual probes when batch group test did not return results
                val remaining = if (batchSucceeded) emptyList() else leafNodes.filter { it.name !in validMap }
                if (remaining.isNotEmpty()) {
                    val gate = Semaphore(6)
                    val results = coroutineScope {
                        remaining.map { node ->
                            async {
                                gate.withPermit {
                                    val (ms, err) = measureNodeDelay(node.name)
                                    updateNodeItem(node.name) { it.copy(delayMs = ms ?: -1, testing = false) }
                                    Triple(node.name, ms, err)
                                }
                            }
                        }.awaitAll()
                    }
                    results.forEach { (name, ms, err) ->
                        if (ms != null && ms > 0) {
                            validMap[name] = ms
                        } else if (firstError == null && !err.isNullOrBlank()) {
                            firstError = "$name: $err"
                        }
                    }
                }

                // Update group node rows (e.g. 自动择优) with the fastest valid child delay
                val bestLeafDelay = validMap.values.minOrNull()
                groupNodes.forEach { g ->
                    updateNodeItem(g.name) { it.copy(delayMs = bestLeafDelay ?: -1, testing = false) }
                }

                if (validMap.isEmpty()) {
                    val detail = firstError?.let { "（$it）" }.orEmpty()
                    withContext(Dispatchers.Main.immediate) {
                        statusMessage = "测速完成：0/${leafNodes.size.coerceAtLeast(snapshot.size)} 个节点可用"
                        errorMessage = "所有节点均超时$detail。若同时开启了其他系统 VPN 请先关闭，或尝试打开下方「忽略节点自签 TLS 证书」后重试。"
                    }
                    ClashCoreController.appendLog("[Delay] All nodes timed out. First error: ${firstError ?: "timeout"}")
                } else if (selectFastest) {
                    val fastest = validMap.minBy { it.value }
                    if (switchNodeOnController(fastest.key)) {
                        DynamicProxyRouter.evictConnections()
                        withContext(Dispatchers.Main.immediate) {
                            selectedNode = fastest.key
                            settingsStore.clashSelectedNode = fastest.key
                            statusMessage = "已自动切换最快节点：${fastest.key} (${fastest.value} ms)"
                        }
                        ClashCoreController.updateNotificationNode(fastest.key)
                        if (isEnabled) reconnectDiscordGateway()
                    }
                } else {
                    withContext(Dispatchers.Main.immediate) {
                        statusMessage = "测速完成：${validMap.size}/${leafNodes.size.coerceAtLeast(1)} 个节点可用"
                    }
                }
            } finally {
                snapshot.forEach { n ->
                    updateNodeItem(n.name) { if (it.testing) it.copy(testing = false) else it }
                }
                withContext(Dispatchers.Main.immediate) { isTestingAll = false }
            }
        }
    }

    private suspend fun fetchSubscriptionText(url: String): Pair<String, String?> {
        suspend fun requestWith(client: HttpClient): Pair<String, String?> {
            val resp = client.get(url) {
                header(HttpHeaders.UserAgent, "clash.meta/1.19")
                header(HttpHeaders.Accept, "*/*")
            }
            val body = resp.bodyAsText()
            if (!resp.status.isSuccess()) {
                throw IllegalStateException("HTTP ${resp.status.value}")
            }
            val userInfo = resp.headers["Subscription-Userinfo"] ?: resp.headers["subscription-userinfo"]
            return body to userInfo
        }

        // Try direct first (most Chinese users can fetch airport sub links directly);
        // if direct fails and Clash is running, retry through Clash.
        return try {
            requestWith(directClient)
        } catch (directErr: Exception) {
            if (DynamicProxyRouter.clashEnabled) {
                requestWith(fallbackProxiedClient)
            } else {
                throw directErr
            }
        }
    }

    private suspend fun startCoreInternal(
        enableRouting: Boolean,
        rollbackOnFailure: Boolean = false,
        expectedSessionGen: Long? = null,
    ) = coreMutex.withLock {
        val activeGen = expectedSessionGen ?: coreSessionGen
        if (expectedSessionGen != null && (coreSessionGen != expectedSessionGen || !settingsStore.clashEnabled)) {
            return@withLock
        }
        val mixedPort = settingsStore.clashMixedPort.coerceIn(1025, 65000)
        val ctrlPort = settingsStore.clashControllerPort.coerceIn(1025, 65000)
        DynamicProxyRouter.clashMixedPort = mixedPort
        DynamicProxyRouter.clashControllerPort = ctrlPort

        val started = ClashCoreController.start(
            mixedPort = mixedPort,
            controllerPort = ctrlPort,
            skipCertVerify = settingsStore.clashSkipCertVerify
        )
        if (started.isFailure) {
            DynamicProxyRouter.clashEnabled = false
            DynamicProxyRouter.evictConnections()
            withContext(Dispatchers.Main.immediate) {
                isCoreRunning = false
                isEnabled = false
                settingsStore.clashEnabled = false
                errorMessage = started.exceptionOrNull()?.message ?: "内核启动失败"
                statusMessage = null
            }
            return@withLock
        }

        val activeCtrlPort = DynamicProxyRouter.clashControllerPort
        // Wait until mihomo's external-controller responds on 127.0.0.1
        var ready = false
        for (attempt in 0 until 50) {
            delay(200)
            if (!ClashCoreController.isRunning) break
            val ok = runCatching {
                val res = directClient.get {
                    url {
                        protocol = URLProtocol.HTTP
                        host = "127.0.0.1"
                        port = activeCtrlPort
                        appendPathSegments("proxies")
                    }
                    header(HttpHeaders.Authorization, "Bearer ${ClashCoreController.controllerSecret}")
                }
                res.status.isSuccess()
            }.getOrDefault(false)
            if (ok) {
                ready = true
                break
            }
        }

        if (!ready) {
            val tailLog = ClashCoreController.recentLogs().takeLast(3).joinToString(" | ")
            ClashCoreController.stop()
            val restored = if (rollbackOnFailure) ClashCoreController.restoreSubscriptionBackup() else false
            DynamicProxyRouter.clashEnabled = false
            DynamicProxyRouter.evictConnections()
            withContext(Dispatchers.Main.immediate) {
                isCoreRunning = false
                isEnabled = false
                settingsStore.clashEnabled = false
                val rollbackHint = if (restored) "（已自动恢复上一份可用订阅）" else ""
                errorMessage = "内核未能解析订阅配置$rollbackHint：${tailLog.ifBlank { "请确认订阅格式正确" }}"
                statusMessage = null
            }
            return@withLock
        }

        val loaded = runCatching { loadNodesFromController() }.getOrDefault(emptyList())
        if (loaded.isEmpty()) {
            ClashCoreController.stop()
            val restored = if (rollbackOnFailure) ClashCoreController.restoreSubscriptionBackup() else false
            DynamicProxyRouter.clashEnabled = false
            DynamicProxyRouter.evictConnections()
            withContext(Dispatchers.Main.immediate) {
                isCoreRunning = false
                isEnabled = false
                settingsStore.clashEnabled = false
                val hint = if (restored) "（已恢复上一份订阅，请重新开启）" else ""
                errorMessage = "订阅已加载，但未解析出可用节点$hint，请检查订阅链接内容。"
            }
            return@withLock
        }

        if (coreSessionGen != activeGen || (expectedSessionGen != null && !settingsStore.clashEnabled)) {
            ClashCoreController.stop()
            DynamicProxyRouter.clashEnabled = false
            DynamicProxyRouter.evictConnections()
            return@withLock
        }

        lastCoreStartAtMs = getCurrentTimeMillis()
        val desired = settingsStore.clashSelectedNode
            .takeIf { saved -> saved.isNotBlank() && loaded.any { it.name == saved } }
            ?: loaded.firstOrNull { it.name == AUTO_GROUP_NAME }?.name
            ?: loaded.first().name
        val switchedDesired = switchNodeOnController(desired)

        // Final generation check on Main immediately before enabling routing/UI state (no suspend gap after this check)
        val leafCount = loaded.count { !ClashSubscriptionParser.isGroupType(it.type) }.coerceAtLeast(loaded.size)
        val committedNodeName = withContext(Dispatchers.Main.immediate) {
            if (coreSessionGen != activeGen || (expectedSessionGen != null && !settingsStore.clashEnabled)) {
                return@withContext null
            }
            isCoreRunning = true
            if (switchedDesired) {
                selectedNode = desired
                settingsStore.clashSelectedNode = desired
            }
            if (enableRouting) {
                DynamicProxyRouter.clashEnabled = true
                isEnabled = true
                settingsStore.clashEnabled = true
                errorMessage = null
                statusMessage = "已导入 $leafCount 个节点并开启加速（当前：$selectedNode）"
            }
            selectedNode
        }
        if (committedNodeName == null) {
            ClashCoreController.stop()
            DynamicProxyRouter.clashEnabled = false
            DynamicProxyRouter.evictConnections()
            return@withLock
        }
        if (enableRouting) {
            DynamicProxyRouter.evictConnections()
            ClashCoreController.updateNotificationNode(committedNodeName)
            reconnectDiscordGateway()
        }
    }

    private suspend fun loadNodesFromController(): List<ClashNode> {
        val ctrlPort = DynamicProxyRouter.clashControllerPort
        val resp = directClient.get {
            url {
                protocol = URLProtocol.HTTP
                host = "127.0.0.1"
                port = ctrlPort
                appendPathSegments("proxies")
            }
            header(HttpHeaders.Authorization, "Bearer ${ClashCoreController.controllerSecret}")
        }
        val body = resp.bodyAsText()
        val (now, parsed) = ClashSubscriptionParser.parseProxiesResponse(body, GROUP_NAME)
        val merged = withContext(Dispatchers.Main.immediate) {
            val existingDelays = nodes.associate { it.name to it.delayMs }
            val combined = parsed.map { n ->
                val oldDelay = existingDelays[n.name]
                if (n.delayMs == null && oldDelay != null) n.copy(delayMs = oldDelay) else n
            }
            nodes.clear()
            nodes.addAll(combined)
            if (now.isNotBlank() && combined.any { it.name == now }) {
                selectedNode = now
            }
            combined
        }
        return merged
    }

    private suspend fun switchNodeOnController(nodeName: String): Boolean {
        val ctrlPort = DynamicProxyRouter.clashControllerPort
        return runCatching {
            val payload = buildJsonObject { put("name", nodeName) }.toString()
            val resp = directClient.put {
                url {
                    protocol = URLProtocol.HTTP
                    host = "127.0.0.1"
                    port = ctrlPort
                    appendPathSegments(listOf("proxies", GROUP_NAME), encodeSlash = true)
                }
                header(HttpHeaders.Authorization, "Bearer ${ClashCoreController.controllerSecret}")
                contentType(ContentType.Application.Json)
                setBody(payload)
            }
            resp.status.isSuccess()
        }.getOrDefault(false)
    }

    private suspend fun measureGroupDelays(groupName: String): Pair<Map<String, Int>, String?> {
        val ctrlPort = DynamicProxyRouter.clashControllerPort
        suspend fun probe(targetUrl: String): Pair<Map<String, Int>, String?> {
            return try {
                val resp = directClient.get {
                    url {
                        protocol = URLProtocol.HTTP
                        host = "127.0.0.1"
                        port = ctrlPort
                        appendPathSegments(listOf("group", groupName, "delay"), encodeSlash = true)
                    }
                    header(HttpHeaders.Authorization, "Bearer ${ClashCoreController.controllerSecret}")
                    parameter("timeout", DELAY_TIMEOUT_MS)
                    parameter("url", targetUrl)
                }
                val body = resp.bodyAsText()
                if (!resp.status.isSuccess()) {
                    emptyMap<String, Int>() to "HTTP ${resp.status.value}: ${ClashSubscriptionParser.extractErrorMessage(body)}"
                } else {
                    ClashSubscriptionParser.parseGroupDelayResponse(body) to null
                }
            } catch (e: Exception) {
                emptyMap<String, Int>() to (e.message ?: "请求异常")
            }
        }

        val first = probe(PRIMARY_DELAY_TEST_URL)
        if (first.first.isNotEmpty()) return first
        val second = probe(FALLBACK_DELAY_TEST_URL)
        return if (second.first.isNotEmpty()) second else (emptyMap<String, Int>() to (second.second ?: first.second))
    }

    private suspend fun measureNodeDelay(nodeName: String): Pair<Int?, String?> {
        val ctrlPort = DynamicProxyRouter.clashControllerPort
        suspend fun probe(targetUrl: String): Pair<Int?, String?> {
            return try {
                val resp = directClient.get {
                    url {
                        protocol = URLProtocol.HTTP
                        host = "127.0.0.1"
                        port = ctrlPort
                        appendPathSegments(listOf("proxies", nodeName, "delay"), encodeSlash = true)
                    }
                    header(HttpHeaders.Authorization, "Bearer ${ClashCoreController.controllerSecret}")
                    parameter("timeout", DELAY_TIMEOUT_MS)
                    parameter("url", targetUrl)
                }
                val body = resp.bodyAsText()
                if (!resp.status.isSuccess()) {
                    null to "HTTP ${resp.status.value}: ${ClashSubscriptionParser.extractErrorMessage(body)}"
                } else {
                    val ms = ClashSubscriptionParser.parseDelayResponse(body)
                    if (ms != null) ms to null else null to ClashSubscriptionParser.extractErrorMessage(body)
                }
            } catch (e: Exception) {
                null to (e.message ?: "请求异常")
            }
        }

        val first = probe(PRIMARY_DELAY_TEST_URL)
        if (first.first != null) return first
        val second = probe(FALLBACK_DELAY_TEST_URL)
        return if (second.first != null) second else (null to (second.second ?: first.second))
    }

    private suspend fun updateNodeItem(name: String, transform: (ClashNode) -> ClashNode) {
        withContext(Dispatchers.Main.immediate) {
            val idx = nodes.indexOfFirst { it.name == name }
            if (idx >= 0) {
                nodes[idx] = transform(nodes[idx])
            }
        }
    }
}
