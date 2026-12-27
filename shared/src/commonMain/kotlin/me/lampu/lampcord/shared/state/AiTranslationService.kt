package me.lampu.lampcord.shared.state

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import me.lampu.lampcord.shared.api.httpClientEngine
import me.lampu.lampcord.shared.model.Message
import me.lampu.lampcord.shared.utils.PlatformLock
import me.lampu.lampcord.shared.utils.getCurrentTimeMillis
import me.lampu.lampcord.shared.utils.platformSynchronized

/**
 * Per-message translation UI state.
 */
sealed class AiTranslationState {
    data object Idle : AiTranslationState()
    data object Loading : AiTranslationState()
    data class Translated(
        val text: String,
        val model: String,
        val hidden: Boolean = false,
        val note: String? = null,
        val sourceContentHash: Int = 0,
    ) : AiTranslationState()
    data class Error(val message: String, val silent: Boolean = false) : AiTranslationState()
}

class TranslationRateLimitedException(
    val retryAfterSeconds: Long,
    message: String
) : IllegalStateException(message)

class BatchFormatException(message: String) : IllegalStateException(message)

enum class TranslationStyle(val code: String, val label: String, val shortLabel: String) {
    CASUAL("CASUAL", "Discord 自然口语", "口语"),
    TECH("TECH", "技术 / 开源开发", "技术"),
    GAMING("GAMING", "游戏 / 电竞社区", "游戏"),
    FORMAL("FORMAL", "公告 / 严谨准确", "严谨"),
    CUSTOM("CUSTOM", "自定义提示词", "自定义");

    companion object {
        fun fromCode(code: String?): TranslationStyle? =
            entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) }
    }
}

data class ChannelTranslationContext(
    val channelId: String? = null,
    val guildName: String? = null,
    val categoryName: String? = null,
    val channelName: String? = null,
    val channelTopic: String? = null,
    val channelType: Int? = null,
) {
    fun summaryLine(): String? {
        val parts = buildList {
            guildName?.trim()?.takeIf { it.isNotEmpty() }?.let { add("社区：$it") }
            channelName?.trim()?.takeIf { it.isNotEmpty() }?.let { add("频道：#$it") }
            channelTopic?.trim()?.replace('\n', ' ')?.take(70)?.takeIf { it.isNotEmpty() }?.let { add("主题：$it") }
        }
        return if (parts.isEmpty()) null else parts.joinToString(" / ")
    }
}

data class DeepTranslationResult(
    val translation: String,
    val note: String? = null,
)

data class ChatSummaryBullet(
    val category: String,
    val summary: String,
    val messageId: String? = null,
)

data class SmartReplyCandidate(
    val tone: String,
    val reply: String,
    val zhMeaning: String,
)

data class ExtractedGlossaryEntry(
    val term: String,
    val translation: String,
    val reason: String = "",
)

data class AiApiPreset(
    val name: String,
    val baseUrl: String,
    val defaultModel: String,
    val hint: String
)

val AI_TRANSLATE_PRESETS = listOf(
    AiApiPreset("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat", "性价比高，中文翻译自然"),
    AiApiPreset("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini", "响应快，多语种准确"),
    AiApiPreset("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash", "Google Gemini OpenAI 兼容接口"),
    AiApiPreset("硅基流动", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct", "国内直连速度快"),
    AiApiPreset("OpenRouter", "https://openrouter.ai/api/v1", "google/gemini-2.0-flash-001", "聚合多模型中转"),
)

val AI_GLOSSARY_PRESETS = listOf(
    "欧美群聊梗" to "no cap=说真的\ncooked=寄了/完蛋了\nbased=硬核/说得好\nlowkey=有点/暗暗地\nmid=一般/拉胯\nfr=真的",
    "游戏黑话" to "buff=加强\nnerf=削弱\nmeta=版本答案\nclutch=残局翻盘\nraid=副本/团本\naggro=仇恨值\nwipe=团灭",
    "技术缩写" to "PR=PR\nAPI=API\nSDK=SDK\nLoRA=LoRA\nCI=CI\nbug=Bug",
)

data class MaskedDiscordText(
    val maskedText: String,
    val placeholders: List<String>,
)

@Serializable
private data class ChatCompletionsRequest(
    val model: String,
    val messages: List<ChatCompletionMessage>,
    val temperature: Double = 0.3,
    val stream: Boolean = false,
)

@Serializable
private data class ChatCompletionMessage(
    val role: String,
    val content: String,
)

/**
 * Pure OpenAI-compatible & Free Google Translate helpers (strictly isolated from Discord credentials).
 * Includes:
 * - Zero-token channel style auto-classification (CASUAL / TECH / GAMING / FORMAL)
 * - Context-aware idiomatic Discord prompts + on-demand glossary matching
 * - Discord syntax placeholder masking (`⟦0⟧`)
 * - Micro-batch JSON translation & Deep-Translate with slang notes
 */
object AiTranslationService {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val DISCORD_PROTECTED_REGEX = Regex(
        """```[\s\S]*?```|`[^`\n]+`|<t:\d+(?::[tTdDfFR])?>|</[a-zA-Z0-9_-]+(?:\s+[a-zA-Z0-9_-]+)*:\d+>|<a?:[a-zA-Z0-9_]+:\d+>|<[@#&!]*\d+>|https?://[^\s<>()]+"""
    )
    private val PLACEHOLDER_RESTORE_REGEX = Regex("""[⟦【\[]\s*(\d+)\s*[⟧】\]]""")
    private val VERSIONED_ENDPOINT_SUFFIX_REGEX = Regex("""(?:/v\d+|/openai|/compatible-mode)$""", RegexOption.IGNORE_CASE)
    private val LOCAL_HOST_REGEX = Regex("""^https?://(?:localhost|127\.0\.0\.1|10\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+|172\.(?:1[6-9]|2\d|3[0-1])\.\d+\.\d+)(?::\d+)?(?:/|$)""", RegexOption.IGNORE_CASE)
    private val PLACEHOLDER_ONLY_REGEX = Regex("""⟦\s*\d+\s*⟧""")
    private val ORPHAN_LEADING_THINK_REGEX = Regex("""^\s*[\s\S]*?</think>\s*""", RegexOption.IGNORE_CASE)
    private val THINK_BLOCK_REGEX = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val UNCLOSED_THINK_REGEX = Regex("""<think>[\s\S]*$""", RegexOption.IGNORE_CASE)
    private val JSON_FENCE_REGEX = Regex("""^```(?:json)?\s*|\s*```$""", RegexOption.IGNORE_CASE)
    private val DEEP_TRANS_FALLBACK_REGEX = Regex(""""translation"\s*:\s*"((?:[^"\\]|\\.)*)"""")
    private val NON_CHAT_MODEL_KEYWORDS = listOf(
        "embedding", "embed", "rerank", "tts", "whisper", "asr", "dall-e",
        "flux", "stable-diffusion", "moderation", "bge-", "speech", "audio-preview", "image-gen"
    )
    private val RECOMMENDED_TRANSLATE_MODEL_KEYWORDS = listOf(
        "flash", "mini", "deepseek-chat", "deepseek-v3", "qwen", "haiku", "4o-mini", "gpt-4.1-mini"
    )

    private val thinkingUnsupportedLock = PlatformLock()
    private val thinkingUnsupportedKeys = linkedSetOf<String>()

    private val SKIP_SHORT_SLANG = setOf(
        "ok", "okay", "kk", "gg", "ggs", "lol", "lmao", "rofl", "ty", "thx", "np",
        "wp", "ez", "idk", "brb", "afk", "wtf", "omg", "xd", "haha", "hahaha",
        "hehe", "yes", "no", "yep", "nope", "hi", "hey", "yo", "sup", "gn", "gm",
        "rip", "f", "w", "l", "+1", "gl", "hf", "glhf", "o7"
    )

    private val TECH_KEYWORDS = listOf(
        "dev", "develop", "code", "coding", "git", "github", "api", "sdk", "bug", "bugs",
        "issue", "support", "help", "docs", "doc", "linux", "python", "rust", "kotlin",
        "java", "swift", "android", "ios", "web", "frontend", "backend", "docker", "server",
        "ai", "llm", "ml", "comfyui", "lora", "stable-diffusion", "model", "prompt", "plugin",
        "script", "cli", "build", "release", "patch", "tech", "hardware", "firmware",
        "开发", "技术", "代码", "报错", "插件", "脚本", "模型", "源码", "工程", "编程", "教程", "求助"
    )

    private val GAMING_KEYWORDS = listOf(
        "game", "gaming", "lfg", "raid", "pvp", "pve", "rank", "ranked", "build", "builds",
        "meta", "squad", "clan", "team", "esport", "valorant", "league", "lol", "cs2", "csgo",
        "dota", "genshin", "honkai", "starrail", "minecraft", "apex", "overwatch", "steam",
        "xbox", "playstation", "nintendo", "mod", "mods", "dlc", "boss", "quest", "rpg",
        "mmo", "fps", "gacha", "arknights", "wuthering", "palworld", "elden", "helldivers",
        "游戏", "开黑", "组队", "攻略", "副本", "排位", "联机", "模组", "电竞", "战绩", "配队"
    )

    private val FORMAL_KEYWORDS = listOf(
        "announce", "announcement", "news", "changelog", "update", "updates", "rule", "rules",
        "faq", "guide", "wiki", "notice", "policy", "info", "information", "press", "blog",
        "公告", "更新", "日志", "规则", "指南", "须知", "通知", "资讯", "新闻", "说明"
    )

    /**
     * Zero-token local classifier that matches a Discord guild/channel to the most fitting translation style.
     */
    fun detectChannelStyle(context: ChannelTranslationContext?): TranslationStyle {
        if (context == null) return TranslationStyle.CASUAL
        if (context.channelType == 5) return TranslationStyle.FORMAL

        val channelSignal = listOfNotNull(context.channelName, context.categoryName, context.channelTopic)
            .joinToString(" ")
            .lowercase()
        val guildSignal = context.guildName.orEmpty().lowercase()

        fun score(keywords: List<String>): Int {
            var s = 0
            for (kw in keywords) {
                val matchedChannel = containsTerm(channelSignal, kw)
                val matchedGuild = containsTerm(guildSignal, kw)
                if (matchedChannel) s += 3
                if (matchedGuild) s += 2
            }
            return s
        }

        val techScore = score(TECH_KEYWORDS)
        val gamingScore = score(GAMING_KEYWORDS)
        val formalScore = score(FORMAL_KEYWORDS)

        val maxScore = maxOf(techScore, gamingScore, formalScore)
        if (maxScore <= 0) return TranslationStyle.CASUAL
        return when {
            formalScore >= 3 && formalScore >= techScore && formalScore >= gamingScore -> TranslationStyle.FORMAL
            techScore >= gamingScore && techScore >= formalScore -> TranslationStyle.TECH
            gamingScore > techScore && gamingScore >= formalScore -> TranslationStyle.GAMING
            else -> TranslationStyle.FORMAL
        }
    }

    private fun containsTerm(haystackLower: String, termLower: String): Boolean {
        if (haystackLower.isEmpty() || termLower.isEmpty()) return false
        val firstIsAsciiWord = termLower.first() in 'a'..'z' || termLower.first() in '0'..'9'
        val lastIsAsciiWord = termLower.last() in 'a'..'z' || termLower.last() in '0'..'9'
        if (!firstIsAsciiWord && !lastIsAsciiWord) return haystackLower.contains(termLower)
        var start = haystackLower.indexOf(termLower)
        while (start >= 0) {
            val beforeOk = !firstIsAsciiWord || start == 0 || !haystackLower[start - 1].isLetterOrDigit()
            val end = start + termLower.length
            val afterOk = !lastIsAsciiWord || end >= haystackLower.length || !haystackLower[end].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            start = haystackLower.indexOf(termLower, start + 1)
        }
        return false
    }

    /**
     * Parses user glossary lines (`source=target` preferred; falls back to `:` / `：` only when `=` is absent).
     */
    fun parseGlossary(rawGlossary: String): List<Pair<String, String>> {
        if (rawGlossary.isBlank()) return emptyList()
        return rawGlossary.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
            .mapNotNull { line ->
                val eqIdx = line.indexOf('=')
                val sepIdx = if (eqIdx > 0 && eqIdx < line.lastIndex) {
                    eqIdx
                } else {
                    line.indexOfFirst { it == ':' || it == '：' }
                }
                if (sepIdx <= 0 || sepIdx >= line.lastIndex) return@mapNotNull null
                val src = line.substring(0, sepIdx).trim()
                val dst = line.substring(sepIdx + 1).trim()
                if (src.isNotEmpty() && dst.isNotEmpty()) src to dst else null
            }
            .take(500)
            .toList()
    }

    /**
     * Filters glossary to ONLY terms appearing in [texts] so unused glossary rows cost 0 tokens.
     */
    fun matchGlossaryForTexts(rawGlossary: String, texts: List<String>): List<Pair<String, String>> {
        val entries = parseGlossary(rawGlossary)
        if (entries.isEmpty() || texts.isEmpty()) return emptyList()
        val combinedLower = texts.joinToString("\n").lowercase()
        return entries.filter { (src, _) -> containsTerm(combinedLower, src.lowercase()) }.take(12)
    }

    fun maskDiscordTokens(text: String): MaskedDiscordText {
        val tokens = mutableListOf<String>()
        val masked = DISCORD_PROTECTED_REGEX.replace(text) { match ->
            val idx = tokens.size
            tokens.add(match.value)
            "⟦$idx⟧"
        }
        return MaskedDiscordText(maskedText = masked, placeholders = tokens)
    }

    fun unmaskDiscordTokens(translated: String, placeholders: List<String>): String {
        if (placeholders.isEmpty()) return translated
        return PLACEHOLDER_RESTORE_REGEX.replace(translated) { match ->
            val idx = match.groupValues[1].toIntOrNull()
            if (idx != null && idx in placeholders.indices) placeholders[idx] else match.value
        }
    }

    fun isLocalEndpoint(rawBaseUrl: String): Boolean =
        LOCAL_HOST_REGEX.containsMatchIn(rawBaseUrl.trim())

    fun hasTranslatableContentAfterMasking(maskedText: String): Boolean {
        val stripped = PLACEHOLDER_ONLY_REGEX.replace(maskedText, " ")
        return stripped.any { it.isLetterOrDigit() }
    }

    fun normalizeApiBaseUrl(rawBaseUrl: String): String {
        val url = rawBaseUrl.trim().trimEnd('/').removeSuffix("/models")
        return if (url.startsWith("http://", ignoreCase = true) && !isLocalEndpoint(url)) {
            "https://" + url.substring(7)
        } else url
    }

    fun resolveChatCompletionsUrl(rawBaseUrl: String): String {
        val trimmed = normalizeApiBaseUrl(rawBaseUrl)
        if (trimmed.isEmpty()) return "https://api.openai.com/v1/chat/completions"
        if (trimmed.endsWith("/chat/completions", ignoreCase = true)) return trimmed
        if (VERSIONED_ENDPOINT_SUFFIX_REGEX.containsMatchIn(trimmed) ||
            trimmed.contains("/v1beta/openai", ignoreCase = true)
        ) {
            return "$trimmed/chat/completions"
        }
        return "$trimmed/v1/chat/completions"
    }

    /**
     * Derives the OpenAI-compatible `/models` endpoint URL from user-entered Base URL.
     */
    fun resolveModelsUrl(rawBaseUrl: String): String {
        val chatUrl = resolveChatCompletionsUrl(rawBaseUrl)
        return chatUrl.dropLast("/chat/completions".length) + "/models"
    }

    /**
     * Parses OpenAI/OpenRouter/Gemini/NewAPI `/models` JSON, strips `models/` prefixes,
     * filters out non-chat models (embeddings/TTS/image), and ranks lightweight translation models first.
     */
    fun parseModelsResponse(responseBody: String): List<String> {
        return runCatching {
            val root = json.parseToJsonElement(responseBody).jsonObject
            val rawArray = root["data"]?.jsonArray ?: root["models"]?.jsonArray ?: return emptyList()
            val cleaned = rawArray.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull
                    ?: obj["name"]?.jsonPrimitive?.contentOrNull
                    ?: return@mapNotNull null
                id.trim().removePrefix("models/").takeIf { it.isNotEmpty() }
            }.distinct()

            val chatOnly = cleaned.filterNot { id ->
                val lower = id.lowercase()
                NON_CHAT_MODEL_KEYWORDS.any { lower.contains(it) }
            }.ifEmpty { cleaned }

            chatOnly.sortedWith(
                compareByDescending<String> { id ->
                    val lower = id.lowercase()
                    if (RECOMMENDED_TRANSLATE_MODEL_KEYWORDS.any { lower.contains(it) }) 1 else 0
                }.thenBy { it.lowercase() }
            )
        }.getOrDefault(emptyList())
    }

    suspend fun fetchAvailableModels(baseUrl: String, apiKey: String): Result<List<String>> {
        val cleanKey = apiKey.trim()
        val isLocal = isLocalEndpoint(baseUrl)
        if (cleanKey.isBlank() && !isLocal) {
            return Result.failure(IllegalStateException("请先填写 API Key 再获取模型列表"))
        }
        val url = resolveModelsUrl(baseUrl)
        return try {
            val response = httpClient.get(url) {
                if (cleanKey.isNotBlank()) {
                    header(HttpHeaders.Authorization, "Bearer $cleanKey")
                }
                header(HttpHeaders.Accept, "application/json")
            }
            if (!response.status.isSuccess()) {
                val message = when (response.status.value) {
                    401, 403 -> "认证失败，请检查 API Key 和模型访问权限"
                    404 -> "模型列表地址不存在，请核对 Base URL 或手动填写模型"
                    429 -> "提供商已限流，请稍后再试"
                    else -> "获取模型列表失败，请检查服务状态"
                }
                Result.failure(IllegalStateException("$message（HTTP ${response.status.value}）"))
            } else {
                val models = parseModelsResponse(response.bodyAsText())
                if (models.isEmpty()) {
                    Result.failure(IllegalStateException("接口未返回可用模型列表，请手动填写模型名称"))
                } else {
                    Result.success(models)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException("无法连接模型服务，请检查 HTTPS 地址、证书及网络"))
        }
    }

    fun needsTranslation(content: String, targetLang: String = "简体中文"): Boolean {
        val stripped = DISCORD_PROTECTED_REGEX.replace(content, " ").trim()
        if (stripped.length < 2) return false
        val normalizedWord = stripped.lowercase().trimEnd('.', '!', '?', '~', ',')
        if (normalizedWord in SKIP_SHORT_SLANG) return false

        var cjkCount = 0
        var jpKanaCount = 0
        var koHangulCount = 0
        var latinCount = 0
        var otherLetterCount = 0

        for (ch in stripped) {
            val code = ch.code
            when {
                code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0xF900..0xFAFF -> cjkCount++
                code in 0x3040..0x30FF -> jpKanaCount++
                code in 0xAC00..0xD7AF -> koHangulCount++
                (ch in 'a'..'z') || (ch in 'A'..'Z') -> latinCount++
                ch.isLetter() -> otherLetterCount++
            }
        }

        val totalLetters = cjkCount + jpKanaCount + koHangulCount + latinCount + otherLetterCount
        if (totalLetters < 2) return false

        val targetCode = mapTargetLangToGoogleCode(targetLang)
        return when (targetCode) {
            "zh-CN", "zh-TW" -> {
                val foreign = jpKanaCount * 2 + koHangulCount * 2 + latinCount + otherLetterCount
                if (foreign == 0) return false
                if (cjkCount > 0 && cjkCount.toFloat() / (cjkCount + foreign).toFloat() >= 0.5f) return false
                if (cjkCount == 0 && foreign < 2) return false
                true
            }
            "en" -> {
                val nonLatin = cjkCount + jpKanaCount + koHangulCount + otherLetterCount
                nonLatin >= 1 && (latinCount.toFloat() / totalLetters.toFloat() < 0.8f)
            }
            "ja" -> {
                val jpChars = cjkCount + jpKanaCount
                !(jpKanaCount > 0 && jpChars.toFloat() / totalLetters.toFloat() >= 0.6f)
            }
            "ko" -> koHangulCount.toFloat() / totalLetters.toFloat() < 0.6f
            else -> true
        }
    }

    fun needsChineseTranslation(content: String): Boolean = needsTranslation(content, "简体中文")

    fun parseCompletionResponse(responseBody: String): Result<String> {
        return try {
            val root = json.parseToJsonElement(responseBody).jsonObject
            root["error"]?.let { errEl ->
                val msg = (errEl as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: errEl.toString()
                return Result.failure(IllegalStateException(msg))
            }
            val choices = root["choices"]?.jsonArray
            val first = choices?.firstOrNull()?.jsonObject
            val content = first?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
                ?: first?.get("text")?.jsonPrimitive?.contentOrNull
                ?: return Result.failure(IllegalStateException("AI 接口返回格式异常，未找到译文内容"))
            val cleaned = stripReasoningBlocks(content)
            if (cleaned.isEmpty()) {
                Result.failure(IllegalStateException("AI 返回了空译文"))
            } else {
                Result.success(cleaned)
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("解析 AI 响应失败: ${e.message}"))
        }
    }

    /**
     * Strips paired `<think>...</think>`, prefilled orphan `... </think>`, and truncated unclosed `<think>...`.
     */
    fun stripReasoningBlocks(raw: String): String {
        var s = raw
        if (!s.contains("<think>", ignoreCase = true) && s.contains("</think>", ignoreCase = true)) {
            s = ORPHAN_LEADING_THINK_REGEX.replace(s, "")
        }
        s = THINK_BLOCK_REGEX.replace(s, "")
        s = UNCLOSED_THINK_REGEX.replace(s, "")
        return s.trim()
    }

    fun parseBatchTranslationMap(rawOutput: String): Map<String, String> {
        return runCatching {
            val trimmed = JSON_FENCE_REGEX.replace(rawOutput.trim(), "").trim()
            val start = trimmed.indexOf('{')
            val end = trimmed.lastIndexOf('}')
            if (start < 0 || end <= start) return emptyMap()
            val obj = json.parseToJsonElement(trimmed.substring(start, end + 1)).jsonObject
            buildMap {
                obj.forEach { (k, v) ->
                    val text = (v as? JsonPrimitive)?.contentOrNull?.trim()
                    if (!text.isNullOrEmpty()) put(k, text)
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun parseDeepTranslationJson(rawOutput: String): DeepTranslationResult? {
        return runCatching {
            val trimmed = JSON_FENCE_REGEX.replace(rawOutput.trim(), "").trim()
            val start = trimmed.indexOf('{')
            val end = trimmed.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val obj = json.parseToJsonElement(trimmed.substring(start, end + 1)).jsonObject
            val trans = obj["translation"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: return null
            val note = obj["note"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            DeepTranslationResult(translation = trans, note = note)
        }.getOrNull()
    }

    /**
     * Parses JSON array `[{"term":"...","translation":"...","reason":"..."}]` returned by manual glossary extraction.
     */
    fun parseExtractedGlossaryJson(rawOutput: String): List<ExtractedGlossaryEntry> {
        return runCatching {
            val trimmed = JSON_FENCE_REGEX.replace(rawOutput.trim(), "").trim()
            val start = trimmed.indexOf('[')
            val end = trimmed.lastIndexOf(']')
            if (start < 0 || end <= start) return emptyList()
            val arr = json.parseToJsonElement(trimmed.substring(start, end + 1)).jsonArray
            val seen = mutableSetOf<String>()
            buildList {
                for (el in arr) {
                    val obj = el as? JsonObject ?: continue
                    val term = obj["term"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val trans = obj["translation"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val reason = obj["reason"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (term.isNotEmpty() && trans.isNotEmpty() && seen.add(term.lowercase())) {
                        add(ExtractedGlossaryEntry(term = term, translation = trans, reason = reason))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Merges selected extracted glossary entries into existing `term=translation` glossary text without duplicates.
     */
    fun mergeGlossaryEntries(existingRaw: String, newEntries: List<ExtractedGlossaryEntry>): Pair<String, Int> {
        val existingPairs = parseGlossary(existingRaw)
        val existingKeys = existingPairs.map { it.first.lowercase() }.toMutableSet()
        val addedLines = mutableListOf<String>()
        for (entry in newEntries) {
            val cleanTerm = entry.term.replace('\n', ' ').replace('=', ' ').trim()
            val cleanTrans = entry.translation.replace('\n', ' ').trim()
            if (cleanTerm.isEmpty() || cleanTrans.isEmpty()) continue
            if (existingKeys.add(cleanTerm.lowercase())) {
                addedLines.add("$cleanTerm=$cleanTrans")
            }
        }
        if (addedLines.isEmpty()) return existingRaw.trim() to 0
        val base = existingRaw.trim()
        val merged = if (base.isEmpty()) addedLines.joinToString("\n") else "$base\n${addedLines.joinToString("\n")}"
        return merged to addedLines.size
    }

    /**
     * Builds the OpenAI-compatible request JSON using model-fingerprint + provider-protocol mapping
     * to disable thinking cleanly without causing HTTP 400 on incompatible models (`o1/o3/o4`, `gemini-2.5-pro`, `Qwen2.5`).
     */
    fun buildChatCompletionPayloadJson(
        endpoint: String,
        model: String,
        systemPrompt: String,
        text: String,
        temperature: Double,
        disableThinking: Boolean,
    ): String {
        val endpointLower = endpoint.lowercase()
        val modelLower = model.lowercase().substringAfterLast('/')
        val isOpenAiOSeries = modelLower.startsWith("o1") ||
            modelLower.startsWith("o3") ||
            modelLower.startsWith("o4")
        val isPureReasoner = modelLower.contains("deepseek-r1") ||
            modelLower.contains("deepseek-reasoner") ||
            modelLower.startsWith("qwq")

        val obj = buildJsonObject {
            put("model", model)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", text)
                })
            })
            // OpenAI o1/o3/o4 reject temperature parameter with HTTP 400
            if (!isOpenAiOSeries) {
                put("temperature", temperature)
            }
            put("stream", false)

            if (disableThinking && !isPureReasoner) {
                when {
                    endpointLower.contains("openrouter.ai") -> {
                        putJsonObject("reasoning") {
                            put("enabled", false)
                        }
                    }
                    endpointLower.contains("siliconflow.cn") || endpointLower.contains("siliconflow.com") -> {
                        if (modelLower.contains("qwen3") ||
                            modelLower.contains("deepseek-v3.1") ||
                            modelLower.contains("deepseek-v3.2") ||
                            modelLower.contains("glm-4.5") ||
                            modelLower.contains("glm-4.6") ||
                            modelLower.contains("glm-4.7") ||
                            modelLower.contains("hunyuan")
                        ) {
                            put("enable_thinking", false)
                        }
                    }
                    endpointLower.contains("volces.com") ||
                        endpointLower.contains("bigmodel.cn") ||
                        modelLower.contains("doubao-seed") ||
                        modelLower.contains("glm-4.5") ||
                        modelLower.contains("glm-4.6") ||
                        modelLower.contains("glm-4.7") -> {
                        putJsonObject("thinking") {
                            put("type", "disabled")
                        }
                    }
                    modelLower.contains("gemini-2.5-flash") -> {
                        put("reasoning_effort", "none")
                    }
                    modelLower.contains("gemini-2.5-pro") -> {
                        put("reasoning_effort", "low")
                    }
                    modelLower.contains("gemini-3") -> {
                        put("reasoning_effort", "minimal")
                    }
                    modelLower.contains("qwen3") ||
                        modelLower.contains("deepseek-v3.1") ||
                        modelLower.contains("deepseek-v3.2") ||
                        modelLower.contains("hunyuan-t1") -> {
                        put("enable_thinking", false)
                    }
                    modelLower.startsWith("gpt-5.1") ||
                        modelLower.startsWith("gpt-5.2") ||
                        modelLower.startsWith("gpt-5.4") -> {
                        put("reasoning_effort", "none")
                    }
                    modelLower.startsWith("gpt-5") -> {
                        put("reasoning_effort", "minimal")
                    }
                    isOpenAiOSeries -> {
                        put("reasoning_effort", "low")
                    }
                }
            }
        }
        return obj.toString()
    }

    fun parseGoogleTranslateResponse(responseBody: String): Result<String> {
        return try {
            val root = json.parseToJsonElement(responseBody).jsonArray
            val sentences = root.firstOrNull()?.jsonArray
                ?: return Result.failure(IllegalStateException("Google 翻译返回格式异常"))
            val merged = buildString {
                for (item in sentences) {
                    val part = item.jsonArray.firstOrNull()?.jsonPrimitive?.contentOrNull
                    if (!part.isNullOrEmpty()) append(part)
                }
            }.trim()
            if (merged.isEmpty()) {
                Result.failure(IllegalStateException("Google 翻译返回为空"))
            } else {
                Result.success(merged)
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("解析 Google 翻译失败: ${e.message}"))
        }
    }

    fun mapTargetLangToGoogleCode(targetLang: String): String {
        val norm = targetLang.trim().lowercase()
        return when {
            norm.contains("繁") || norm.contains("tw") || norm.contains("hk") -> "zh-TW"
            norm == "en" || norm.contains("english") || norm.contains("英") -> "en"
            norm == "ja" || norm == "jp" || norm.contains("日") -> "ja"
            norm == "ko" || norm == "kr" || norm.contains("韩") -> "ko"
            else -> "zh-CN"
        }
    }

    private fun styleInstruction(style: TranslationStyle, customPrompt: String): String {
        if (style == TranslationStyle.CUSTOM && customPrompt.isNotBlank()) {
            return customPrompt.trim()
        }
        return when (style) {
            TranslationStyle.TECH ->
                "当前为技术/开源开发社区语境：译文需严谨准确、逻辑清晰，保留常见技术缩写、框架名、参数名与代码术语（如 PR/API/SDK/Bug/LoRA/CLI 等不强行意译）。"
            TranslationStyle.GAMING ->
                "当前为游戏/电竞玩家社区语境：请意译优先，将常见游戏术语和玩家黑话（如 buff/nerf/meta/clutch/diff/aggro/raid/wipe/gank/carry 等）翻成地道的中文玩家口语，还原开黑氛围。"
            TranslationStyle.FORMAL ->
                "当前为社区公告/资讯/规则语境：译文需准确、克制、条理清晰，完整传达关键信息与时间节点，不随意添加口语调侃。"
            else ->
                "当前为 Discord 群聊/日常聊天语境：请网感意译优先于字面直译，自然转化欧美网络缩写与俚语（如 fr/ngl/tbh/no cap/cooked/based/mid/lowkey/smh 等），还原说话人的真实语气（调侃、反问或吐槽），避免生硬翻译腔与播音腔，保留通用英文词与人名。"
        }
    }

    private fun formatContextAndGlossaryBlock(
        channelContext: ChannelTranslationContext?,
        recentContextLines: List<String>,
        matchedGlossary: List<Pair<String, String>>,
    ): String = buildString {
        val summary = channelContext?.summaryLine()
        val cleanRecent = recentContextLines
            .map { it.replace('\n', ' ').trim().take(80) }
            .filter { it.isNotEmpty() }
            .take(3)
        if (summary != null || cleanRecent.isNotEmpty()) {
            append("\n【语境参考（仅供理解指代与话题，严禁将其混入译文输出）】")
            if (summary != null) append("\n- ").append(summary)
            if (cleanRecent.isNotEmpty()) {
                append("\n- 邻近对话：").append(cleanRecent.joinToString(" | "))
            }
        }
        if (matchedGlossary.isNotEmpty()) {
            append("\n【术语对照表（优先遵守）】")
            matchedGlossary.forEach { (src, dst) ->
                append("\n- ").append(src).append(" -> ").append(dst)
            }
        }
    }

    fun buildIncomingSystemPrompt(
        targetLang: String,
        style: TranslationStyle = TranslationStyle.CASUAL,
        customPrompt: String = "",
        channelContext: ChannelTranslationContext? = null,
        recentContextLines: List<String> = emptyList(),
        matchedGlossary: List<Pair<String, String>> = emptyList(),
    ): String {
        val base = "你是一个精通跨文化本地化的 Discord 即时聊天翻译专家。请将用户消息翻译成自然地道的${targetLang}。" +
            styleInstruction(style, customPrompt) +
            "严格原样保留所有 ⟦数字⟧ 占位符、Discord 提及（如 <@123>）、自定义表情代码、Markdown 格式、代码块和网址。不要添加任何解释、引号或前后缀，仅输出译文。"
        return base + formatContextAndGlossaryBlock(channelContext, recentContextLines, matchedGlossary)
    }

    fun buildOutgoingEnglishSystemPrompt(): String = buildOutgoingSystemPrompt("EN", "CASUAL")

    fun buildOutgoingSystemPrompt(
        langCode: String,
        tone: String = "CASUAL",
        recentContextLines: List<String> = emptyList(),
        matchedGlossary: List<Pair<String, String>> = emptyList(),
    ): String {
        val isPolite = tone.equals("POLITE", ignoreCase = true)
        val stylePhrase = when (langCode.uppercase()) {
            "JA", "JP" -> if (isPolite) "polite, clear, respectful Japanese (丁寧語)" else "natural, casual conversational Japanese"
            "KO", "KR" -> if (isPolite) "polite, clear Korean (존댓말)" else "natural, conversational Korean"
            else -> if (isPolite) "clear, polite, well-structured English suitable for technical questions or issue reports"
            else "natural, idiomatic, concise conversational English just like a native Discord user"
        }
        val outputName = when (langCode.uppercase()) {
            "JA", "JP" -> "Japanese"
            "KO", "KR" -> "Korean"
            else -> "English"
        }
        return buildString {
            append("You are a fluent bilingual Discord chat localizer. Translate the user's draft message into $stylePhrase. ")
            append("Strictly preserve every ⟦number⟧ placeholder, Discord mentions (<@123>, <@&123>, <#123>), custom emoji codes (<:name:123>), Markdown formatting, code blocks, and URLs verbatim. ")
            append("Output ONLY the translated $outputName text with no explanations, quotes, or prefixes.")
            val cleanRecent = recentContextLines
                .map { it.replace('\n', ' ').trim().take(80) }
                .filter { it.isNotEmpty() }
                .take(3)
            if (cleanRecent.isNotEmpty()) {
                append("\n[Read-only conversation context for tone & reference only — DO NOT translate this]: ")
                append(cleanRecent.joinToString(" | "))
            }
            if (matchedGlossary.isNotEmpty()) {
                append("\n[Glossary]: ")
                append(matchedGlossary.joinToString("; ") { "${it.first}=${it.second}" })
            }
        }
    }

    suspend fun translateFreeGoogle(
        text: String,
        targetLang: String = "简体中文"
    ): Result<String> {
        val tl = mapTargetLangToGoogleCode(targetLang)
        val masked = maskDiscordTokens(text)
        if (!hasTranslatableContentAfterMasking(masked.maskedText)) return Result.success(text)

        return googleGate.execute {
            requestGoogleTranslation(masked, tl)
        }
    }

    private val googleGate = GoogleTranslationGate()

    private suspend fun requestGoogleTranslation(masked: MaskedDiscordText, tl: String): Result<String> {
        return try {
            val response = httpClient.get("https://translate.googleapis.com/translate_a/single") {
                parameter("client", "gtx")
                parameter("sl", "auto")
                parameter("tl", tl)
                parameter("dt", "t")
                parameter("q", masked.maskedText)
            }
            if (response.status.value == 429) {
                val retrySec = googleGate.retrySeconds(response.headers["Retry-After"])
                return Result.failure(TranslationRateLimitedException(retrySec, "Google 翻译已限流（429）"))
            }
            if (!response.status.isSuccess()) {
                Result.failure(IllegalStateException("免费翻译请求失败 (HTTP ${response.status.value})"))
            } else {
                parseGoogleTranslateResponse(response.bodyAsText()).map { translated ->
                    unmaskDiscordTokens(translated, masked.placeholders)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException("无法连接 Google 翻译，请检查网络后重试"))
        }
    }

    private val httpClient: HttpClient by lazy {
        HttpClient(httpClientEngine()) {
            install(HttpTimeout) {
                requestTimeoutMillis = 25_000
                connectTimeoutMillis = 12_000
                socketTimeoutMillis = 25_000
            }
        }
    }

    suspend fun translate(
        text: String,
        baseUrl: String,
        apiKey: String,
        model: String,
        targetLang: String = "简体中文",
        style: TranslationStyle = TranslationStyle.CASUAL,
        customPrompt: String = "",
        channelContext: ChannelTranslationContext? = null,
        recentContextLines: List<String> = emptyList(),
        matchedGlossary: List<Pair<String, String>> = emptyList(),
        disableThinking: Boolean = true,
    ): Result<String> {
        val cleanKey = apiKey.trim()
        val cleanModel = model.trim()
        if (cleanKey.isBlank() && !isLocalEndpoint(baseUrl)) {
            return Result.failure(IllegalStateException("请先在设置中填写 AI API Key"))
        }
        if (cleanModel.isBlank()) {
            return Result.failure(IllegalStateException("请先填写模型名称（如 deepseek-chat / gpt-4o-mini）"))
        }

        val masked = maskDiscordTokens(text)
        if (!hasTranslatableContentAfterMasking(masked.maskedText)) return Result.success(text)
        val endpoint = resolveChatCompletionsUrl(baseUrl)
        val systemPrompt = buildIncomingSystemPrompt(
            targetLang = targetLang,
            style = style,
            customPrompt = customPrompt,
            channelContext = channelContext,
            recentContextLines = recentContextLines,
            matchedGlossary = matchedGlossary
        )
        val temp = if (style == TranslationStyle.TECH || style == TranslationStyle.FORMAL) 0.2 else 0.3

        return sendChatCompletion(
            endpoint = endpoint,
            apiKey = cleanKey,
            model = cleanModel,
            systemPrompt = systemPrompt,
            text = masked.maskedText,
            temperature = temp,
            disableThinking = disableThinking
        ).map { translated ->
            unmaskDiscordTokens(translated, masked.placeholders)
        }
    }

    suspend fun translateBatch(
        items: List<Pair<String, String>>,
        baseUrl: String,
        apiKey: String,
        model: String,
        targetLang: String = "简体中文",
        style: TranslationStyle = TranslationStyle.CASUAL,
        customPrompt: String = "",
        channelContext: ChannelTranslationContext? = null,
        recentContextLines: List<String> = emptyList(),
        matchedGlossary: List<Pair<String, String>> = emptyList(),
        disableThinking: Boolean = true,
    ): Result<Map<String, String>> {
        val cleanKey = apiKey.trim()
        val cleanModel = model.trim()
        if (cleanKey.isBlank() && !isLocalEndpoint(baseUrl)) {
            return Result.failure(IllegalStateException("请先在设置中填写 AI API Key"))
        }
        if (cleanModel.isBlank()) {
            return Result.failure(IllegalStateException("请先填写模型名称"))
        }
        if (items.isEmpty()) return Result.success(emptyMap())

        val maskedItems = items.map { (id, text) -> id to maskDiscordTokens(text) }
        val payloadJson = buildJsonObject {
            maskedItems.forEach { (id, masked) ->
                put(id, masked.maskedText)
            }
        }.toString()

        val systemPrompt = "你是一个精通跨文化本地化的 Discord 批量翻译专家。用户会输入一个 JSON 对象（key 为消息序号，value 为消息文本）。" +
            "请将每条消息翻译成自然地道的${targetLang}，并严格返回相同 key 的纯 JSON 对象（不要包含 Markdown 代码块或任何解释）。" +
            styleInstruction(style, customPrompt) +
            "必须原样保留所有 ⟦数字⟧ 占位符与 Markdown 格式，绝对不要修改或删除 ⟦数字⟧。" +
            formatContextAndGlossaryBlock(channelContext, recentContextLines, matchedGlossary)

        val endpoint = resolveChatCompletionsUrl(baseUrl)
        val temp = if (style == TranslationStyle.TECH || style == TranslationStyle.FORMAL) 0.2 else 0.3
        return sendChatCompletion(
            endpoint = endpoint,
            apiKey = cleanKey,
            model = cleanModel,
            systemPrompt = systemPrompt,
            text = payloadJson,
            temperature = temp,
            disableThinking = disableThinking
        ).mapCatching { raw ->
            val parsed = parseBatchTranslationMap(raw)
            if (parsed.isEmpty()) {
                throw BatchFormatException("批量翻译返回非 JSON 格式")
            }
            buildMap {
                maskedItems.forEach { (id, masked) ->
                    val translated = parsed[id]
                    if (!translated.isNullOrBlank()) {
                        put(id, unmaskDiscordTokens(translated, masked.placeholders))
                    }
                }
            }
        }
    }

    /**
     * Manually analyzes recent chat messages to extract community jargon, technical terms, and slang
     * that can be merged into the user's Translation Glossary.
     */
    suspend fun extractGlossaryFromChat(
        chatLines: List<String>,
        existingGlossaryRaw: String,
        channelContext: ChannelTranslationContext?,
        baseUrl: String,
        apiKey: String,
        model: String,
        targetLang: String = "简体中文",
        disableThinking: Boolean = true,
    ): Result<List<ExtractedGlossaryEntry>> {
        val cleanKey = apiKey.trim()
        val cleanModel = model.trim()
        if (cleanKey.isBlank() && !isLocalEndpoint(baseUrl)) {
            return Result.failure(IllegalStateException("总结术语需要先在「AI 自动翻译」设置中填写 AI API Key"))
        }
        if (cleanModel.isBlank()) {
            return Result.failure(IllegalStateException("请先在「AI 自动翻译」设置中填写模型名称"))
        }
        val cleanLines = chatLines
            .map { DISCORD_PROTECTED_REGEX.replace(it, " ").replace('\n', ' ').trim() }
            .filter { it.length >= 3 }
            .take(60)
        if (cleanLines.isEmpty()) {
            return Result.failure(IllegalStateException("当前聊天记录里没有足够可分析的文本内容"))
        }

        val existingTerms = parseGlossary(existingGlossaryRaw).map { it.first }.take(40)
        val transcript = buildString {
            var totalChars = 0
            cleanLines.forEachIndexed { idx, line ->
                val clipped = line.take(140)
                if (totalChars + clipped.length > 3600) return@forEachIndexed
                append("${idx + 1}. $clipped\n")
                totalChars += clipped.length
            }
        }

        val contextNote = channelContext?.summaryLine()?.let { "\n频道背景：$it" }.orEmpty()
        val existingNote = if (existingTerms.isNotEmpty()) {
            "\n以下词条已在词库中，请勿重复提取：${existingTerms.joinToString(", ")}"
        } else ""

        val systemPrompt = "你是 Discord 跨文化术语与黑话归纳专家。请从用户提供的近期聊天记录中，提取最多 12 个对后续翻译成${targetLang}最有帮助的「专业术语、社区黑话、常见缩写或易被直译错的专有名词」。" +
            "不要提取普通基础英语单词（如 hello/thanks/good/today）。" +
            "若某个专业缩写/产品名更适合保留原文不译，translation 直接写原词即可。" +
            "严格只返回纯 JSON 数组（不要 Markdown 代码块、不要多余说明），格式如下：" +
            """[{"term":"原文术语/黑话","translation":"推荐中文译法","reason":"15字以内简短解释"}]""" +
            contextNote + existingNote

        val endpoint = resolveChatCompletionsUrl(baseUrl)
        return sendChatCompletion(
            endpoint = endpoint,
            apiKey = cleanKey,
            model = cleanModel,
            systemPrompt = systemPrompt,
            text = transcript,
            temperature = 0.2,
            disableThinking = disableThinking
        ).map { raw ->
            val existingKeys = parseGlossary(existingGlossaryRaw).map { it.first.lowercase() }.toSet()
            parseExtractedGlossaryJson(raw).filter { it.term.lowercase() !in existingKeys }
        }
    }

    /**
     * Deep translation mode (long-press "AI 精翻并解释"): returns polished idiomatic translation + brief slang/context note.
     */
    suspend fun deepTranslateWithNote(
        text: String,
        baseUrl: String,
        apiKey: String,
        model: String,
        targetLang: String = "简体中文",
        style: TranslationStyle = TranslationStyle.CASUAL,
        customPrompt: String = "",
        channelContext: ChannelTranslationContext? = null,
        recentContextLines: List<String> = emptyList(),
        matchedGlossary: List<Pair<String, String>> = emptyList(),
        disableThinking: Boolean = true,
    ): Result<DeepTranslationResult> {
        val cleanKey = apiKey.trim()
        val cleanModel = model.trim()
        if (cleanKey.isBlank() && !isLocalEndpoint(baseUrl)) {
            return Result.failure(IllegalStateException("「AI 精翻并解释」需要先在翻译设置中填写 AI API Key"))
        }
        if (cleanModel.isBlank()) {
            return Result.failure(IllegalStateException("请先在翻译设置中填写模型名称"))
        }
        val masked = maskDiscordTokens(text)
        val systemPrompt = "你是一个顶级的跨文化 Discord 聊天翻译与俚语解析专家。" +
            "请先深入理解语境、隐喻、双关和网络黑话，然后严格返回如下纯 JSON 对象（不要用代码块包裹）：" +
            """{"translation":"最地道自然的${targetLang}意译","note":"若原句含网络黑话/缩写/文化梗/语境指代，用1句极简中文解释（不超过45字）；若只是普通直白句子则返回空字符串"}。""" +
            styleInstruction(style, customPrompt) +
            "必须原样保留所有 ⟦数字⟧ 占位符。" +
            formatContextAndGlossaryBlock(channelContext, recentContextLines, matchedGlossary)

        val endpoint = resolveChatCompletionsUrl(baseUrl)
        return sendChatCompletion(
            endpoint = endpoint,
            apiKey = cleanKey,
            model = cleanModel,
            systemPrompt = systemPrompt,
            text = masked.maskedText,
            temperature = 0.35,
            disableThinking = disableThinking
        ).mapCatching { raw ->
            val parsed = parseDeepTranslationJson(raw)
            if (parsed != null) {
                DeepTranslationResult(
                    translation = unmaskDiscordTokens(parsed.translation, masked.placeholders),
                    note = parsed.note
                )
            } else {
                val regexMatch = DEEP_TRANS_FALLBACK_REGEX.find(raw)?.groupValues?.getOrNull(1)
                    ?.replace("\\\"", "\"")
                    ?.replace("\\n", "\n")
                    ?.trim()
                if (!regexMatch.isNullOrEmpty()) {
                    DeepTranslationResult(
                        translation = unmaskDiscordTokens(regexMatch, masked.placeholders),
                        note = null
                    )
                } else if (!raw.trimStart().startsWith("{")) {
                    DeepTranslationResult(
                        translation = unmaskDiscordTokens(raw, masked.placeholders),
                        note = null
                    )
                } else {
                    throw IllegalStateException("精翻返回 JSON 格式异常，请重试")
                }
            }
        }
    }

    suspend fun translateOutgoingToTarget(
        text: String,
        targetLangCode: String,
        baseUrl: String,
        apiKey: String,
        model: String,
        tone: String = "CASUAL",
        recentContextLines: List<String> = emptyList(),
        matchedGlossary: List<Pair<String, String>> = emptyList(),
        disableThinking: Boolean = true,
    ): Result<String> {
        val cleanKey = apiKey.trim()
        val cleanModel = model.trim()
        if (cleanKey.isBlank() && !isLocalEndpoint(baseUrl)) {
            return Result.failure(IllegalStateException("请先在「AI 自动翻译」设置中填写 API Key"))
        }
        if (cleanModel.isBlank()) {
            return Result.failure(IllegalStateException("请先在「AI 自动翻译」设置中填写模型名称"))
        }
        val masked = maskDiscordTokens(text)
        val endpoint = resolveChatCompletionsUrl(baseUrl)
        return sendChatCompletion(
            endpoint = endpoint,
            apiKey = cleanKey,
            model = cleanModel,
            systemPrompt = buildOutgoingSystemPrompt(
                langCode = targetLangCode,
                tone = tone,
                recentContextLines = recentContextLines,
                matchedGlossary = matchedGlossary
            ),
            text = masked.maskedText,
            temperature = if (tone.equals("POLITE", ignoreCase = true)) 0.2 else 0.35,
            disableThinking = disableThinking
        ).map { translated ->
            unmaskDiscordTokens(translated, masked.placeholders)
        }
    }

    suspend fun translateOutgoingToEnglish(
        text: String,
        baseUrl: String,
        apiKey: String,
        model: String,
    ): Result<String> = translateOutgoingToTarget(
        text = text,
        targetLangCode = "EN",
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = model
    )

    private suspend fun sendChatCompletion(
        endpoint: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        text: String,
        temperature: Double = 0.3,
        disableThinking: Boolean = true,
    ): Result<String> {
        suspend fun execute(payload: String): Pair<Int, String> {
            val response = httpClient.post(endpoint) {
                if (apiKey.isNotBlank()) {
                    header(HttpHeaders.Authorization, "Bearer $apiKey")
                }
                contentType(ContentType.Application.Json)
                setBody(payload)
            }
            if (response.status.value == 429) {
                val retrySec = response.headers["Retry-After"]?.toLongOrNull()?.coerceIn(3L, 30L) ?: 6L
                throw TranslationRateLimitedException(retrySec, "AI 接口触发限流 (429)，${retrySec}秒后自动恢复")
            }
            return response.status.value to response.bodyAsText()
        }

        val capabilityKey = "$endpoint|$model"
        val skipThinkingByMemory = disableThinking && platformSynchronized(thinkingUnsupportedLock) {
            capabilityKey in thinkingUnsupportedKeys
        }
        val initialDisableThinking = disableThinking && !skipThinkingByMemory
        val basePayload = buildChatCompletionPayloadJson(
            endpoint = endpoint,
            model = model,
            systemPrompt = systemPrompt,
            text = text,
            temperature = temperature,
            disableThinking = false
        )
        val initialPayload = if (initialDisableThinking) {
            buildChatCompletionPayloadJson(
                endpoint = endpoint,
                model = model,
                systemPrompt = systemPrompt,
                text = text,
                temperature = temperature,
                disableThinking = true
            )
        } else basePayload
        val actuallyInjectedThinkingParam = initialDisableThinking && initialPayload != basePayload

        return try {
            var (statusCode, bodyText) = execute(initialPayload)
            // Safe auto-fallback ONLY when a thinking-disable parameter was actually injected
            if (actuallyInjectedThinkingParam && (statusCode == 400 || statusCode == 422)) {
                val retry = execute(basePayload)
                statusCode = retry.first
                bodyText = retry.second
                if (statusCode in 200..299) {
                    platformSynchronized(thinkingUnsupportedLock) {
                        thinkingUnsupportedKeys.add(capabilityKey)
                        while (thinkingUnsupportedKeys.size > 128) {
                            val oldest = thinkingUnsupportedKeys.firstOrNull() ?: break
                            thinkingUnsupportedKeys.remove(oldest)
                        }
                    }
                }
            }
            if (statusCode !in 200..299) {
                val parsedErr = parseCompletionResponse(bodyText).exceptionOrNull()?.message
                val summary = parsedErr ?: bodyText.take(180).ifBlank { "HTTP $statusCode" }
                Result.failure(IllegalStateException("请求失败 ($statusCode): $summary"))
            } else {
                parseCompletionResponse(bodyText)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: TranslationRateLimitedException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(IllegalStateException("网络请求失败: ${e.message ?: "请检查网络或 Base URL"}"))
        }
    }

    /**
     * Summarizes recent / unread channel messages into 3-5 concise bullets with exact message IDs
     * so the user can jump directly to any key message.
     */
    suspend fun summarizeMessages(
        messages: List<Triple<String, String, String>>,
        currentUserName: String? = null,
        channelContext: ChannelTranslationContext? = null,
        baseUrl: String,
        apiKey: String,
        model: String,
        targetLang: String = "简体中文",
        disableThinking: Boolean = true,
    ): Result<List<ChatSummaryBullet>> {
        val cleanKey = apiKey.trim()
        val cleanModel = model.trim()
        if (cleanKey.isBlank() && !isLocalEndpoint(baseUrl)) {
            return Result.failure(IllegalStateException("AI 速览需要先在「AI 自动翻译」设置中填写 API Key"))
        }
        if (cleanModel.isBlank()) {
            return Result.failure(IllegalStateException("请先在「AI 自动翻译」设置中填写模型名称"))
        }
        val cleaned = messages
            .map { (id, author, body) ->
                val safeAuthor = author.replace('\n', ' ').replace('\r', ' ').trim().take(40).ifBlank { "成员" }
                Triple(id, safeAuthor, DISCORD_PROTECTED_REGEX.replace(body, " ").replace('\n', ' ').replace('\r', ' ').trim())
            }
            .filter { it.third.isNotEmpty() }
            .takeLast(45)
        if (cleaned.isEmpty()) {
            return Result.failure(IllegalStateException("当前没有可供总结的文字消息"))
        }

        val indexToId = mutableMapOf<Int, String>()
        val transcript = buildString {
            var totalChars = 0
            cleaned.forEachIndexed { idx, (id, author, body) ->
                val num = idx + 1
                val clipped = body.take(140)
                if (totalChars + clipped.length > 4200) return@forEachIndexed
                indexToId[num] = id
                append("[$num] $author: $clipped\n")
                totalChars += clipped.length
            }
        }
        val meNote = currentUserName?.trim()?.takeIf { it.isNotEmpty() }?.let { "\n当前用户昵称：$it（若有人提及或需要该用户行动请优先标注为“提及你”）" }.orEmpty()
        val ctxNote = channelContext?.summaryLine()?.let { "\n频道背景：$it" }.orEmpty()
        val systemPrompt = "你是高效的 Discord 爬楼摘要助手。请将以下按时间顺序排列的聊天记录总结为 3 到 5 条高信息密度的${targetLang}要点。" +
            "每条要点必须带简短分类标签（如：提及你、核心结论、重要信息、待办）以及最对应的原消息序号 idx（整数，取自输入中的 [序号]）。" +
            "严格只返回纯 JSON 数组（不要 Markdown 代码块或任何解释），格式如下：" +
            """[{"category":"核心结论","summary":"不超过45字的中文总结","idx":12}]""" +
            meNote + ctxNote

        val endpoint = resolveChatCompletionsUrl(baseUrl)
        return sendChatCompletion(
            endpoint = endpoint,
            apiKey = cleanKey,
            model = cleanModel,
            systemPrompt = systemPrompt,
            text = transcript,
            temperature = 0.25,
            disableThinking = disableThinking
        ).mapCatching { raw ->
            val parsed = parseChatSummaryJson(raw, indexToId)
            if (parsed.isEmpty()) throw IllegalStateException("AI 速览返回格式异常，请重试")
            parsed
        }
    }

    private fun stripCodeFences(raw: String): String {
        val t = raw.trim()
        if (!t.startsWith("```")) return t
        val firstNl = t.indexOf('\n')
        val withoutStart = if (firstNl >= 0) t.substring(firstNl + 1) else t.removePrefix("```")
        return withoutStart.trim().removeSuffix("```").trim()
    }

    fun parseChatSummaryJson(
        raw: String,
        indexToMessageId: Map<Int, String>
    ): List<ChatSummaryBullet> {
        val cleaned = stripCodeFences(raw)
        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start >= 0 && end > start) {
            val arrText = cleaned.substring(start, end + 1)
            val arr = runCatching { json.parseToJsonElement(arrText) as? JsonArray }.getOrNull()
            if (arr != null) {
                val items = arr.mapNotNull { elem ->
                    val obj = elem as? JsonObject ?: return@mapNotNull null
                    val summary = (obj["summary"] as? JsonPrimitive)?.contentOrNull?.trim()
                        ?: (obj["text"] as? JsonPrimitive)?.contentOrNull?.trim()
                        ?: return@mapNotNull null
                    if (summary.isBlank()) return@mapNotNull null
                    val cat = (obj["category"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { "要点" }
                    val idx = (obj["idx"] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()
                    ChatSummaryBullet(
                        category = cat.take(10),
                        summary = summary,
                        messageId = idx?.let { indexToMessageId[it] }
                    )
                }
                if (items.isNotEmpty()) return items.take(6)
            }
        }
        // Fallback: parse plain bullet lines if model ignored JSON format
        return cleaned.lines()
            .map { it.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim() }
            .filter { it.length >= 4 }
            .take(5)
            .map { ChatSummaryBullet(category = "要点", summary = it, messageId = null) }
    }

    /**
     * Generates 3 distinct bilingual smart-reply candidates for a target message so the user can
     * inspect the Chinese meaning and 1-tap insert a natural foreign-language reply into ChatInputBar.
     */
    suspend fun generateSmartReplies(
        targetMessage: String,
        targetAuthor: String = "对方",
        recentContextLines: List<String> = emptyList(),
        replyLangCode: String = "AUTO",
        channelContext: ChannelTranslationContext? = null,
        baseUrl: String,
        apiKey: String,
        model: String,
        disableThinking: Boolean = true,
    ): Result<List<SmartReplyCandidate>> {
        val cleanKey = apiKey.trim()
        val cleanModel = model.trim()
        if (cleanKey.isBlank() && !isLocalEndpoint(baseUrl)) {
            return Result.failure(IllegalStateException("AI 快捷回复需要先在「AI 自动翻译」设置中填写 API Key"))
        }
        if (cleanModel.isBlank()) {
            return Result.failure(IllegalStateException("请先在「AI 自动翻译」设置中填写模型名称"))
        }
        val cleanMsg = targetMessage.trim()
        if (cleanMsg.isBlank()) {
            return Result.failure(IllegalStateException("该消息没有可回复的文本"))
        }
        val langRule = when (replyLangCode.uppercase()) {
            "EN" -> "请用自然地道的英文（适合 Discord 聊天口语）编写 reply"
            "JA", "JP" -> "请用自然地道的日语编写 reply"
            "KO", "KR" -> "请用自然地道的韩语编写 reply"
            else -> "请使用与原消息相同的语言编写 reply（若原消息为英文则用自然口语英文，日语则用日语，中文则用中文）"
        }
        val safeAuthor = targetAuthor.replace('\n', ' ').replace('\r', ' ').trim().take(40).ifBlank { "对方" }
        val ctxBlock = buildString {
            channelContext?.summaryLine()?.let { append("\n频道背景：$it") }
            if (recentContextLines.isNotEmpty()) {
                append("\n前文语境：\n")
                recentContextLines.takeLast(3).forEach {
                    append("- ${it.replace('\n', ' ').replace('\r', ' ').trim().take(90)}\n")
                }
            }
        }
        val systemPrompt = "你是 Discord 跨语言聊天回复助手。请针对「$safeAuthor」发来的消息，生成 3 条不同态度/角度的简短自然回复候选：" +
            "第1条：友善赞同/顺畅接话；第2条：礼貌追问/补充讨论；第3条：简短致谢或委婉婉拒。" +
            "$langRule；并在 zh 字段给出对应的简短中文意思（不超过25字）。" +
            "严格只返回纯 JSON 数组（不要 Markdown 代码块或多余文字），格式：" +
            """[{"tone":"赞同跟进","reply":"Sounds great, count me in!","zh":"听起来很棒，算我一个！"}]""" +
            ctxBlock

        val endpoint = resolveChatCompletionsUrl(baseUrl)
        return sendChatCompletion(
            endpoint = endpoint,
            apiKey = cleanKey,
            model = cleanModel,
            systemPrompt = systemPrompt,
            text = cleanMsg.take(600),
            temperature = 0.55,
            disableThinking = disableThinking
        ).mapCatching { raw ->
            val parsed = parseSmartRepliesJson(raw)
            if (parsed.isEmpty()) throw IllegalStateException("AI 快捷回复返回格式异常，请重试")
            parsed
        }
    }

    fun parseSmartRepliesJson(raw: String): List<SmartReplyCandidate> {
        val cleaned = stripCodeFences(raw)
        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        val arr = runCatching { json.parseToJsonElement(cleaned.substring(start, end + 1)) as? JsonArray }.getOrNull()
            ?: return emptyList()
        return arr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val reply = (obj["reply"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return@mapNotNull null
            if (reply.isBlank()) return@mapNotNull null
            val tone = (obj["tone"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { "推荐回复" }
            val zh = (obj["zh"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: (obj["zhMeaning"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: ""
            SmartReplyCandidate(tone = tone.take(10), reply = reply, zhMeaning = zh)
        }.take(3)
    }
}

private data class PendingAutoBatchItem(
    val messageId: String,
    val content: String,
    val cacheKey: String,
    val targetLang: String,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val style: TranslationStyle,
    val customPrompt: String,
    val channelContext: ChannelTranslationContext?,
    val recentContextLines: List<String>,
)

/**
 * Reactive store managing automatic micro-batched & manual AI translations,
 * auto-detected per-channel styles, context-aware prompts, on-demand glossary matching,
 * deep slang explanations, debounced persistent LRU caching, and HTTP 429 backoff.
 */
class AiTranslationStore(
    private val settingsStore: SettingsStore,
    private val scope: CoroutineScope,
) {
    private companion object {
        const val MAX_CACHED_TEXTS = 2000
        const val MAX_PERSISTED_TEXTS = 1500
        const val MAX_PERSISTED_ENTRY_CHARS = 2000
        const val MAX_OBSERVED_MESSAGES = 1000
        const val MAX_CONCURRENT_REQUESTS = 3
        const val PERSIST_DEBOUNCE_MS = 1500L
        const val MICRO_BATCH_WINDOW_MS = 55L
        const val MICRO_BATCH_MAX_ITEMS = 6
        const val MICRO_BATCH_MAX_CHARS = 1600
        const val AUTO_RETRY_COOLDOWN_MS = 15_000L
        const val ENGINE_FREE_GOOGLE = "FREE_GOOGLE"
        const val ENGINE_AI_API = "AI_API"
        const val CACHE_KEY_SEP = "\u001F"
        const val NOTE_VALUE_SEP = "\u001E"
        const val RAW_CACHE_PREF_KEY = "ai_translate_cache_v1"
        const val CACHE_FILE_NAME = "ai_translate_cache_v1.json"
        const val OVERRIDE_AUTO = "AUTO"
        const val OVERRIDE_MANUAL = "MANUAL"
    }

    private data class CachedTranslationRecord(
        val text: String,
        val model: String,
        val note: String? = null,
    )

    private val lock = PlatformLock()
    private val semaphore = Semaphore(MAX_CONCURRENT_REQUESTS)
    private val cacheJson = Json { ignoreUnknownKeys = true }

    private val messageStates = mutableMapOf<String, MutableState<AiTranslationState>>()
    private val processedMessageSignature = mutableMapOf<String, String>()
    private val latestContentHashByMessage = mutableMapOf<String, Int>()
    private val failedAutoRetryAfter = mutableMapOf<String, Long>()
    private val textCache = linkedMapOf<String, CachedTranslationRecord>()
    private val modelsCache = mutableMapOf<String, List<String>>()
    private val pendingBatchQueue = mutableListOf<PendingAutoBatchItem>()

    private var translationJob: Job = kotlinx.coroutines.SupervisorJob()
    private var translationScope: CoroutineScope = CoroutineScope(scope.coroutineContext + translationJob)
    private var persistJob: Job? = null
    private var batchFlushJob: Job? = null
    private var rateLimitUntilEpochMs: Long = 0L

    var cachedCount by mutableStateOf(0)
        private set

    init {
        // Load persisted translation cache asynchronously off the main thread to avoid cold-start jank/ANR
        scope.launch(Dispatchers.IO) {
            loadPersistedCache()
        }
    }

    private fun buildLegacyCacheKey(targetLang: String, content: String): String =
        "$targetLang$CACHE_KEY_SEP${content.trim()}"

    private fun buildScopedCacheKey(
        engine: String,
        styleCode: String,
        targetLang: String,
        content: String,
        model: String = if (engine == ENGINE_AI_API) settingsStore.aiTranslateModel else "",
        customPromptHash: Int = if (engine == ENGINE_AI_API) settingsStore.aiTranslateCustomPrompt.trim().hashCode() else 0,
    ): String = "$engine$CACHE_KEY_SEP$model$CACHE_KEY_SEP$customPromptHash$CACHE_KEY_SEP$styleCode$CACHE_KEY_SEP$targetLang$CACHE_KEY_SEP${content.trim()}"

    private fun loadPersistedCache() {
        runCatching {
            val fromFile = runCatching { me.lampu.lampcord.shared.utils.readInternalFile(CACHE_FILE_NAME) }.getOrNull()
            val raw = if (!fromFile.isNullOrBlank()) {
                fromFile
            } else {
                // One-time migration from legacy EncryptedSharedPreferences to plain cache file
                val legacyRaw = me.lampu.lampcord.shared.settings.Settings.shared.getRawString(RAW_CACHE_PREF_KEY, "{}")
                if (legacyRaw.isNotBlank() && legacyRaw != "{}") {
                    runCatching {
                        me.lampu.lampcord.shared.utils.writeInternalFile(CACHE_FILE_NAME, legacyRaw)
                        me.lampu.lampcord.shared.settings.Settings.shared.putRawString(RAW_CACHE_PREF_KEY, "{}")
                    }
                }
                legacyRaw
            }
            if (raw.isBlank() || raw == "{}") return
            val map = cacheJson.decodeFromString<Map<String, String>>(raw)
            platformSynchronized(lock) {
                map.forEach { (k, v) ->
                    val normalizedKey = k.replace("\u0000", CACHE_KEY_SEP)
                    if (v.isNotBlank() && normalizedKey !in textCache) {
                        val sepIdx = v.indexOf(NOTE_VALUE_SEP)
                        val record = if (sepIdx > 0) {
                            CachedTranslationRecord(
                                text = v.substring(0, sepIdx),
                                model = "cached",
                                note = v.substring(sepIdx + 1).takeIf { it.isNotBlank() }
                            )
                        } else {
                            CachedTranslationRecord(text = v, model = "cached", note = null)
                        }
                        textCache[normalizedKey] = record
                    }
                }
                cachedCount = textCache.size
            }
        }
    }

    private fun lookupCacheLocked(cacheKey: String, legacyFallbackKey: String? = null): CachedTranslationRecord? {
        val primary = textCache.remove(cacheKey)
        if (primary != null) {
            textCache[cacheKey] = primary
            return primary
        }
        if (legacyFallbackKey != null && legacyFallbackKey != cacheKey) {
            val legacy = textCache.remove(legacyFallbackKey)
            if (legacy != null) {
                textCache[legacyFallbackKey] = legacy
                return legacy
            }
        }
        return null
    }

    private fun putCacheLocked(cacheKey: String, translated: String, model: String, note: String? = null) {
        textCache.remove(cacheKey)
        textCache[cacheKey] = CachedTranslationRecord(text = translated, model = model, note = note)
        while (textCache.size > MAX_CACHED_TEXTS) {
            val oldest = textCache.keys.firstOrNull() ?: break
            textCache.remove(oldest)
        }
        cachedCount = textCache.size
    }

    private fun schedulePersistCache() {
        val oldJob = platformSynchronized(lock) { persistJob }
        oldJob?.cancel()
        val newJob = scope.launch(Dispatchers.IO) {
            delay(PERSIST_DEBOUNCE_MS)
            val snapshot = platformSynchronized(lock) {
                textCache.entries
                    .filter { it.key.length <= MAX_PERSISTED_ENTRY_CHARS && it.value.text.length <= MAX_PERSISTED_ENTRY_CHARS }
                    .takeLast(MAX_PERSISTED_TEXTS)
                    .associate { (k, rec) ->
                        val encodedVal = if (!rec.note.isNullOrBlank()) "${rec.text}$NOTE_VALUE_SEP${rec.note}" else rec.text
                        k to encodedVal
                    }
            }
            runCatching {
                me.lampu.lampcord.shared.utils.writeInternalFile(
                    CACHE_FILE_NAME,
                    cacheJson.encodeToString(snapshot)
                )
            }
        }
        platformSynchronized(lock) { persistJob = newJob }
    }

    private fun parseChannelOverrides(): Map<String, String> {
        val raw = settingsStore.aiTranslateChannelOverridesJson
        if (raw.isBlank() || raw == "{}") return emptyMap()
        return runCatching { cacheJson.decodeFromString<Map<String, String>>(raw) }
            .getOrDefault(emptyMap())
    }

    private fun parseChannelStyleOverrides(): Map<String, String> {
        val raw = settingsStore.aiTranslateChannelStylesJson
        if (raw.isBlank() || raw == "{}") return emptyMap()
        return runCatching { cacheJson.decodeFromString<Map<String, String>>(raw) }
            .getOrDefault(emptyMap())
    }

    fun channelStyleOverride(channelId: String?): String? {
        if (channelId.isNullOrBlank()) return null
        return parseChannelStyleOverrides()[channelId]
    }

    fun setChannelStyleOverride(channelId: String, modeCode: String) {
        val map = parseChannelStyleOverrides().toMutableMap()
        if (modeCode.equals("AUTO", ignoreCase = true)) {
            map.remove(channelId)
        } else {
            map[channelId] = modeCode.uppercase()
        }
        settingsStore.aiTranslateChannelStylesJson = cacheJson.encodeToString(map)
    }

    /**
     * Resolves the active translation style for a channel:
     * 1. Explicit per-channel style override (if user long-pressed `译` to pin a style),
     * 2. Else global style mode if not AUTO,
     * 3. Else automatic local classification from guild/category/channel name & topic.
     */
    fun resolveEffectiveStyle(channelContext: ChannelTranslationContext?): TranslationStyle {
        val channelOverride = channelStyleOverride(channelContext?.channelId)
        if (!channelOverride.isNullOrBlank() && !channelOverride.equals("AUTO", ignoreCase = true)) {
            TranslationStyle.fromCode(channelOverride)?.let { return it }
        }
        val globalMode = settingsStore.aiTranslateStyleMode.uppercase()
        if (globalMode != "AUTO") {
            TranslationStyle.fromCode(globalMode)?.let { return it }
        }
        return AiTranslationService.detectChannelStyle(channelContext)
    }

    fun channelOverrideState(channelId: String?): String? {
        if (channelId.isNullOrBlank()) return null
        return parseChannelOverrides()[channelId]
    }

    fun isAutoTranslateEffective(channelId: String?): Boolean {
        val override = channelOverrideState(channelId)
        return when (override) {
            OVERRIDE_AUTO -> true
            OVERRIDE_MANUAL -> false
            else -> settingsStore.aiTranslateEnabled && settingsStore.aiTranslateAuto
        }
    }

    fun toggleChannelAutoTranslate(channelId: String): Boolean {
        val currentEffective = isAutoTranslateEffective(channelId)
        val nextEffective = !currentEffective
        val overrides = parseChannelOverrides().toMutableMap()
        overrides[channelId] = if (nextEffective) OVERRIDE_AUTO else OVERRIDE_MANUAL
        settingsStore.aiTranslateChannelOverridesJson = cacheJson.encodeToString(overrides)
        if (nextEffective && !settingsStore.aiTranslateEnabled) {
            settingsStore.aiTranslateEnabled = true
        }
        return nextEffective
    }

    fun peekCachedTranslation(content: String, channelContext: ChannelTranslationContext? = null): String? {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return null
        val targetLang = settingsStore.aiTranslateTargetLang.ifBlank { "简体中文" }
        val engine = settingsStore.aiTranslateEngine
        val style = resolveEffectiveStyle(channelContext)
        val scopedKey = buildScopedCacheKey(engine, style.code, targetLang, trimmed)
        val legacyKey = buildLegacyCacheKey(targetLang, trimmed)
        return platformSynchronized(lock) {
            textCache[scopedKey]?.text ?: textCache[legacyKey]?.text
        }
    }

    fun stateFor(
        messageId: String,
        content: String = "",
        channelContext: ChannelTranslationContext? = null,
    ): State<AiTranslationState> = platformSynchronized(lock) {
        val state = messageStates.getOrPut(messageId) { mutableStateOf(AiTranslationState.Idle) }
        val trimmed = content.trim()
        val prevHash = latestContentHashByMessage[messageId]
        val contentHash = if (trimmed.isEmpty()) 0 else trimmed.hashCode()
        val cur = state.value
        if (trimmed.isEmpty()) {
            if (prevHash != null && prevHash != 0) {
                latestContentHashByMessage[messageId] = 0
                state.value = AiTranslationState.Idle
                processedMessageSignature.remove(messageId)
            }
        } else {
            latestContentHashByMessage[messageId] = contentHash
            val contentChanged = (prevHash != null && prevHash != contentHash) ||
                (cur is AiTranslationState.Translated && cur.sourceContentHash != 0 && cur.sourceContentHash != contentHash)
            if (contentChanged) {
                state.value = AiTranslationState.Idle
                processedMessageSignature.remove(messageId)
            }
        }
        if (state.value is AiTranslationState.Idle && trimmed.isNotEmpty()) {
            val targetLang = settingsStore.aiTranslateTargetLang.ifBlank { "简体中文" }
            val engine = settingsStore.aiTranslateEngine
            val style = resolveEffectiveStyle(channelContext)
            val scopedKey = buildScopedCacheKey(engine, style.code, targetLang, trimmed)
            val legacyKey = if (engine == ENGINE_FREE_GOOGLE) buildLegacyCacheKey(targetLang, trimmed) else null
            val cached = lookupCacheLocked(scopedKey, legacyFallbackKey = legacyKey)
            if (cached != null) {
                state.value = AiTranslationState.Translated(
                    text = cached.text,
                    model = cached.model,
                    hidden = false,
                    note = cached.note,
                    sourceContentHash = contentHash
                )
            }
        }
        trimObservedStatesLocked()
        state
    }

    fun requestAutoTranslation(
        message: Message,
        isMe: Boolean,
        channelContext: ChannelTranslationContext? = null,
        recentContextLines: List<String> = emptyList(),
    ) {
        val content = message.content.trim()
        if (content.isBlank() || message.isPending || message.isDeleted) return

        val targetLang = settingsStore.aiTranslateTargetLang.ifBlank { "简体中文" }
        val engine = settingsStore.aiTranslateEngine
        val style = resolveEffectiveStyle(channelContext)
        val scopedKey = buildScopedCacheKey(engine, style.code, targetLang, content)
        val legacyKey = if (engine == ENGINE_FREE_GOOGLE) buildLegacyCacheKey(targetLang, content) else null
        val contentHash = content.hashCode()
        val restoredFromCache = platformSynchronized(lock) {
            val cached = lookupCacheLocked(scopedKey, legacyFallbackKey = legacyKey) ?: return@platformSynchronized false
            val state = messageStates.getOrPut(message.id) { mutableStateOf(AiTranslationState.Idle) }
            val existing = state.value
            val keepHidden = existing is AiTranslationState.Translated && existing.hidden && existing.sourceContentHash == contentHash
            val note = cached.note ?: (existing as? AiTranslationState.Translated)?.takeIf { it.sourceContentHash == contentHash }?.note
            state.value = AiTranslationState.Translated(cached.text, cached.model, hidden = keepHidden, note = note, sourceContentHash = contentHash)
            true
        }
        if (restoredFromCache) return

        if (!isAutoTranslateEffective(message.channel_id)) return
        if (settingsStore.aiTranslateEngine == ENGINE_AI_API &&
            settingsStore.aiTranslateApiKey.isBlank() &&
            !AiTranslationService.isLocalEndpoint(settingsStore.aiTranslateApiBaseUrl)
        ) return
        if (isMe && !settingsStore.aiTranslateIncludeSelf) return
        if (!AiTranslationService.needsTranslation(content, targetLang)) return

        val now = getCurrentTimeMillis()
        val blockedByCooldown = platformSynchronized(lock) {
            if (engine == ENGINE_AI_API && now < rateLimitUntilEpochMs) return@platformSynchronized true
            val retryAfter = failedAutoRetryAfter[message.id] ?: 0L
            now < retryAfter
        }
        if (blockedByCooldown) return

        enqueueTranslation(
            messageId = message.id,
            content = content,
            force = false,
            silentError = true,
            channelContext = channelContext,
            recentContextLines = recentContextLines
        )
    }

    fun translateManually(
        message: Message,
        force: Boolean = false,
        channelContext: ChannelTranslationContext? = null,
        recentContextLines: List<String> = emptyList(),
    ) {
        val content = message.content.trim()
        if (content.isBlank()) return
        platformSynchronized(lock) {
            failedAutoRetryAfter.remove(message.id)
        }
        enqueueTranslation(
            messageId = message.id,
            content = content,
            force = force,
            silentError = false,
            channelContext = channelContext,
            recentContextLines = recentContextLines
        )
    }

    fun deepTranslateManually(
        message: Message,
        channelContext: ChannelTranslationContext? = null,
        recentContextLines: List<String> = emptyList(),
    ) {
        val content = message.content.trim()
        if (content.isBlank()) return
        val targetLang = settingsStore.aiTranslateTargetLang.ifBlank { "简体中文" }
        val baseUrl = settingsStore.aiTranslateApiBaseUrl
        val apiKey = settingsStore.aiTranslateApiKey
        val model = settingsStore.aiTranslateModel
        val style = resolveEffectiveStyle(channelContext)
        val customPrompt = settingsStore.aiTranslateCustomPrompt
        val useContext = settingsStore.aiTranslateContextEnabled
        val matchedGlossary = AiTranslationService.matchGlossaryForTexts(settingsStore.aiTranslateGlossary, listOf(content))
        val cacheKey = buildScopedCacheKey(ENGINE_AI_API, style.code, targetLang, content)

        val contentHash = content.hashCode()
        platformSynchronized(lock) {
            latestContentHashByMessage[message.id] = contentHash
            failedAutoRetryAfter.remove(message.id)
            val state = messageStates.getOrPut(message.id) { mutableStateOf(AiTranslationState.Idle) }
            state.value = AiTranslationState.Loading
        }

        translationScope.launch(Dispatchers.IO) {
            val res = try {
                semaphore.withPermit {
                    AiTranslationService.deepTranslateWithNote(
                        text = content,
                        baseUrl = baseUrl,
                        apiKey = apiKey,
                        model = model,
                        targetLang = targetLang,
                        style = style,
                        customPrompt = customPrompt,
                        channelContext = if (useContext) channelContext else null,
                        recentContextLines = if (useContext) recentContextLines else emptyList(),
                        matchedGlossary = matchedGlossary,
                        disableThinking = settingsStore.aiTranslateDisableThinking
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                platformSynchronized(lock) {
                    val expected = latestContentHashByMessage[message.id]
                    if (expected == null || expected == contentHash) {
                        messageStates[message.id]?.let { st ->
                            if (st.value is AiTranslationState.Loading) st.value = AiTranslationState.Idle
                        }
                    }
                }
                throw e
            }
            var shouldPersist = false
            platformSynchronized(lock) {
                val isStillLatest = latestContentHashByMessage[message.id].let { it == null || it == contentHash }
                res.fold(
                    onSuccess = { deep ->
                        putCacheLocked(cacheKey, deep.translation, model, note = deep.note)
                        if (isStillLatest) {
                            val state = messageStates.getOrPut(message.id) { mutableStateOf(AiTranslationState.Idle) }
                            state.value = AiTranslationState.Translated(
                                text = deep.translation,
                                model = model,
                                hidden = false,
                                note = deep.note,
                                sourceContentHash = contentHash
                            )
                        }
                        shouldPersist = true
                    },
                    onFailure = { err ->
                        if (isStillLatest) {
                            val state = messageStates.getOrPut(message.id) { mutableStateOf(AiTranslationState.Idle) }
                            state.value = AiTranslationState.Error(err.message ?: "精翻失败", silent = false)
                        }
                    }
                )
            }
            if (shouldPersist) schedulePersistCache()
        }
    }

    suspend fun extractGlossaryFromMessages(
        chatLines: List<String>,
        channelContext: ChannelTranslationContext? = null,
    ): Result<List<ExtractedGlossaryEntry>> {
        val targetLang = settingsStore.aiTranslateTargetLang.ifBlank { "简体中文" }
        return semaphore.withPermit {
            AiTranslationService.extractGlossaryFromChat(
                chatLines = chatLines,
                existingGlossaryRaw = settingsStore.aiTranslateGlossary,
                channelContext = channelContext,
                baseUrl = settingsStore.aiTranslateApiBaseUrl,
                apiKey = settingsStore.aiTranslateApiKey,
                model = settingsStore.aiTranslateModel,
                targetLang = targetLang,
                disableThinking = settingsStore.aiTranslateDisableThinking
            )
        }
    }

    suspend fun summarizeChannelMessages(
        messages: List<Triple<String, String, String>>,
        currentUserName: String? = null,
        channelContext: ChannelTranslationContext? = null,
    ): Result<List<ChatSummaryBullet>> = withContext(Dispatchers.IO) {
        val targetLang = settingsStore.aiTranslateTargetLang.ifBlank { "简体中文" }
        semaphore.withPermit {
            AiTranslationService.summarizeMessages(
                messages = messages,
                currentUserName = currentUserName,
                channelContext = channelContext,
                baseUrl = settingsStore.aiTranslateApiBaseUrl,
                apiKey = settingsStore.aiTranslateApiKey,
                model = settingsStore.aiTranslateModel,
                targetLang = targetLang,
                disableThinking = settingsStore.aiTranslateDisableThinking
            )
        }
    }

    suspend fun generateSmartRepliesForMessage(
        targetMessage: String,
        targetAuthor: String = "对方",
        recentContextLines: List<String> = emptyList(),
        channelContext: ChannelTranslationContext? = null,
    ): Result<List<SmartReplyCandidate>> = withContext(Dispatchers.IO) {
        semaphore.withPermit {
            AiTranslationService.generateSmartReplies(
                targetMessage = targetMessage,
                targetAuthor = targetAuthor,
                recentContextLines = recentContextLines,
                replyLangCode = "AUTO",
                channelContext = channelContext,
                baseUrl = settingsStore.aiTranslateApiBaseUrl,
                apiKey = settingsStore.aiTranslateApiKey,
                model = settingsStore.aiTranslateModel,
                disableThinking = settingsStore.aiTranslateDisableThinking
            )
        }
    }

    fun mergeIntoGlossary(entries: List<ExtractedGlossaryEntry>): Int {
        val (merged, addedCount) = AiTranslationService.mergeGlossaryEntries(
            existingRaw = settingsStore.aiTranslateGlossary,
            newEntries = entries
        )
        if (addedCount > 0) {
            settingsStore.aiTranslateGlossary = merged
        }
        return addedCount
    }

    fun toggleHidden(messageId: String) {
        platformSynchronized(lock) {
            val st = messageStates[messageId] ?: return@platformSynchronized
            val cur = st.value
            if (cur is AiTranslationState.Translated) {
                st.value = cur.copy(hidden = !cur.hidden)
            }
        }
    }

    fun hideTranslation(messageId: String) {
        platformSynchronized(lock) {
            val st = messageStates[messageId] ?: return@platformSynchronized
            val cur = st.value
            if (cur is AiTranslationState.Translated) {
                st.value = cur.copy(hidden = true)
            } else {
                st.value = AiTranslationState.Idle
            }
        }
    }

    suspend fun fetchModels(
        baseUrl: String = settingsStore.aiTranslateApiBaseUrl,
        apiKey: String = settingsStore.aiTranslateApiKey,
        forceRefresh: Boolean = false,
    ): Result<List<String>> {
        val cacheKey = "${baseUrl.trim()}|${apiKey.trim().hashCode()}"
        if (!forceRefresh) {
            platformSynchronized(lock) { modelsCache[cacheKey] }?.let { return Result.success(it) }
        }
        val res = AiTranslationService.fetchAvailableModels(baseUrl, apiKey)
        if (res.isSuccess) {
            val list = res.getOrThrow()
            platformSynchronized(lock) { modelsCache[cacheKey] = list }
        }
        return res
    }

    /**
     * Cancels in-flight translation batching and clears observed per-message UI states on account switch,
     * while preserving global API provider credentials, model settings, and glossary.
     */
    fun resetForAccountSwitch() {
        val jobsToCancel = platformSynchronized(lock) {
            val bJob = batchFlushJob
            batchFlushJob = null
            val oldTranslationJob = translationJob
            val nextJob = kotlinx.coroutines.SupervisorJob()
            translationJob = nextJob
            translationScope = CoroutineScope(scope.coroutineContext + nextJob)
            rateLimitUntilEpochMs = 0L
            pendingBatchQueue.clear()
            processedMessageSignature.clear()
            latestContentHashByMessage.clear()
            failedAutoRetryAfter.clear()
            messageStates.clear()
            listOfNotNull(bJob, oldTranslationJob)
        }
        jobsToCancel.forEach { it.cancel() }
    }

    fun clearCache() {
        val jobsToCancel = platformSynchronized(lock) {
            val pJob = persistJob
            val bJob = batchFlushJob
            persistJob = null
            batchFlushJob = null
            val oldTranslationJob = translationJob
            val nextJob = kotlinx.coroutines.SupervisorJob()
            translationJob = nextJob
            translationScope = CoroutineScope(scope.coroutineContext + nextJob)
            rateLimitUntilEpochMs = 0L
            pendingBatchQueue.clear()
            textCache.clear()
            processedMessageSignature.clear()
            latestContentHashByMessage.clear()
            failedAutoRetryAfter.clear()
            messageStates.values.forEach { it.value = AiTranslationState.Idle }
            cachedCount = 0
            listOfNotNull(pJob, bJob, oldTranslationJob)
        }
        jobsToCancel.forEach { it.cancel() }
        runCatching {
            me.lampu.lampcord.shared.utils.deleteInternalFile(CACHE_FILE_NAME)
            me.lampu.lampcord.shared.settings.Settings.shared.putRawString(RAW_CACHE_PREF_KEY, "{}")
        }
    }

    suspend fun translateDraftToTarget(
        rawText: String,
        targetLangCode: String = settingsStore.aiTranslateOutgoingLang,
        tone: String = settingsStore.aiTranslateOutgoingTone,
        recentContextLines: List<String> = emptyList(),
    ): Result<String> {
        val text = rawText.trim()
        if (text.isBlank()) {
            return Result.failure(IllegalStateException("请先输入要翻译的内容"))
        }

        val langCode = targetLangCode.uppercase().ifBlank { "EN" }
        val cleanTone = tone.uppercase().ifBlank { "CASUAL" }
        val apiKey = settingsStore.aiTranslateApiKey.trim()
        val useApiKey = settingsStore.aiTranslateEngine == ENGINE_AI_API
        val engineTag = if (useApiKey) settingsStore.aiTranslateModel else "Google免费翻译"
        val cacheKey = "OUT_$langCode$CACHE_KEY_SEP$cleanTone$CACHE_KEY_SEP$engineTag$CACHE_KEY_SEP$text"

        val useContext = settingsStore.aiTranslateContextEnabled
        if (!useContext || recentContextLines.isEmpty()) {
            platformSynchronized(lock) {
                lookupCacheLocked(cacheKey)?.text
            }?.let { return Result.success(it) }
        }
        val matchedGlossary = AiTranslationService.matchGlossaryForTexts(settingsStore.aiTranslateGlossary, listOf(text))

        val result = semaphore.withPermit {
            if (useApiKey) {
                AiTranslationService.translateOutgoingToTarget(
                    text = text,
                    targetLangCode = langCode,
                    baseUrl = settingsStore.aiTranslateApiBaseUrl,
                    apiKey = apiKey,
                    model = settingsStore.aiTranslateModel,
                    tone = cleanTone,
                    recentContextLines = if (useContext) recentContextLines else emptyList(),
                    matchedGlossary = matchedGlossary,
                    disableThinking = settingsStore.aiTranslateDisableThinking
                )
            } else {
                val googleTarget = when (langCode) {
                    "JA", "JP" -> "Japanese"
                    "KO", "KR" -> "Korean"
                    else -> "English"
                }
                AiTranslationService.translateFreeGoogle(
                    text = text,
                    targetLang = googleTarget
                )
            }
        }

        if (result.isSuccess) {
            val translated = result.getOrThrow()
            platformSynchronized(lock) {
                putCacheLocked(cacheKey, translated, engineTag)
            }
            schedulePersistCache()
        }
        return result
    }

    suspend fun translateDraftToEnglish(rawText: String): Result<String> =
        translateDraftToTarget(rawText = rawText, targetLangCode = "EN")

    suspend fun testConnection(
        engine: String = settingsStore.aiTranslateEngine,
        baseUrl: String = settingsStore.aiTranslateApiBaseUrl,
        apiKey: String = settingsStore.aiTranslateApiKey,
        model: String = settingsStore.aiTranslateModel,
        targetLang: String = settingsStore.aiTranslateTargetLang,
    ): Result<String> {
        val lang = targetLang.ifBlank { "简体中文" }
        return if (engine == ENGINE_FREE_GOOGLE) {
            AiTranslationService.translateFreeGoogle(
                text = "No cap, that update is lowkey fire!",
                targetLang = lang
            )
        } else {
            AiTranslationService.translate(
                text = "No cap, that update is lowkey fire!",
                baseUrl = baseUrl,
                apiKey = apiKey,
                model = model,
                targetLang = lang,
                style = TranslationStyle.CASUAL,
                disableThinking = settingsStore.aiTranslateDisableThinking
            )
        }
    }

    private fun enqueueTranslation(
        messageId: String,
        content: String,
        force: Boolean,
        silentError: Boolean,
        channelContext: ChannelTranslationContext?,
        recentContextLines: List<String>,
    ) {
        val engine = settingsStore.aiTranslateEngine
        val targetLang = settingsStore.aiTranslateTargetLang.ifBlank { "简体中文" }
        val baseUrl = settingsStore.aiTranslateApiBaseUrl
        val apiKey = settingsStore.aiTranslateApiKey
        val model = if (engine == ENGINE_FREE_GOOGLE) "Google免费翻译" else settingsStore.aiTranslateModel
        val style = resolveEffectiveStyle(channelContext)
        val customPrompt = settingsStore.aiTranslateCustomPrompt
        val useContext = settingsStore.aiTranslateContextEnabled
        val effectiveContext = if (useContext) channelContext else null
        val effectiveRecent = if (useContext) recentContextLines else emptyList()
        val cacheKey = buildScopedCacheKey(engine, style.code, targetLang, content)
        val legacyKey = if (engine == ENGINE_FREE_GOOGLE) buildLegacyCacheKey(targetLang, content) else null
        val contentHash = content.hashCode()
        val signature = "$engine$CACHE_KEY_SEP${style.code}$CACHE_KEY_SEP$targetLang$CACHE_KEY_SEP$contentHash$CACHE_KEY_SEP$model"

        val shouldRun = platformSynchronized(lock) {
            latestContentHashByMessage[messageId] = contentHash
            val state = messageStates.getOrPut(messageId) { mutableStateOf(AiTranslationState.Idle) }
            if (!force) {
                val cached = lookupCacheLocked(cacheKey, legacyFallbackKey = legacyKey)
                if (cached != null) {
                    processedMessageSignature[messageId] = signature
                    val existing = state.value
                    val keepHidden = existing is AiTranslationState.Translated && existing.hidden && existing.sourceContentHash == contentHash && silentError
                    val keepNote = cached.note ?: (existing as? AiTranslationState.Translated)?.takeIf { it.sourceContentHash == contentHash }?.note
                    state.value = AiTranslationState.Translated(
                        text = cached.text,
                        model = cached.model,
                        hidden = keepHidden,
                        note = keepNote,
                        sourceContentHash = contentHash
                    )
                    return@platformSynchronized false
                }
                if (processedMessageSignature[messageId] == signature) {
                    return@platformSynchronized false
                }
            }
            processedMessageSignature[messageId] = signature
            state.value = AiTranslationState.Loading
            true
        }

        if (!shouldRun) return

        if (silentError && !force && engine == ENGINE_AI_API && content.length <= 600) {
            enqueueAutoBatchItem(
                PendingAutoBatchItem(
                    messageId = messageId,
                    content = content,
                    cacheKey = cacheKey,
                    targetLang = targetLang,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    model = model,
                    style = style,
                    customPrompt = customPrompt,
                    channelContext = effectiveContext,
                    recentContextLines = effectiveRecent
                )
            )
            return
        }

        translationScope.launch(Dispatchers.IO) {
            runSingleTranslation(
                messageId = messageId,
                content = content,
                engine = engine,
                targetLang = targetLang,
                baseUrl = baseUrl,
                apiKey = apiKey,
                model = model,
                style = style,
                customPrompt = customPrompt,
                channelContext = effectiveContext,
                recentContextLines = effectiveRecent,
                cacheKey = cacheKey,
                silentError = silentError
            )
        }
    }

    private fun enqueueAutoBatchItem(item: PendingAutoBatchItem) {
        val triggerFlushNow = platformSynchronized(lock) {
            pendingBatchQueue.add(item)
            val shouldFlushNow = pendingBatchQueue.size >= MICRO_BATCH_MAX_ITEMS
            if (!shouldFlushNow && batchFlushJob == null) {
                batchFlushJob = translationScope.launch(Dispatchers.IO) {
                    delay(MICRO_BATCH_WINDOW_MS)
                    flushAutoBatchQueue()
                }
            }
            shouldFlushNow
        }
        if (triggerFlushNow) {
            translationScope.launch(Dispatchers.IO) { flushAutoBatchQueue() }
        }
    }

    private suspend fun flushAutoBatchQueue() {
        val currentJob = kotlin.coroutines.coroutineContext[Job]
        val batch = platformSynchronized(lock) {
            // CRITICAL: Never cancel the timer coroutine itself when it calls flushAutoBatchQueue()!
            if (batchFlushJob != null && batchFlushJob !== currentJob) {
                batchFlushJob?.cancel()
            }
            batchFlushJob = null
            if (pendingBatchQueue.isEmpty()) return@platformSynchronized emptyList<PendingAutoBatchItem>()
            val picked = mutableListOf<PendingAutoBatchItem>()
            var chars = 0
            val first = pendingBatchQueue.first()
            val iter = pendingBatchQueue.iterator()
            while (iter.hasNext() && picked.size < MICRO_BATCH_MAX_ITEMS) {
                val cand = iter.next()
                if (cand.baseUrl != first.baseUrl ||
                    cand.model != first.model ||
                    cand.targetLang != first.targetLang ||
                    cand.style != first.style ||
                    cand.channelContext?.channelId != first.channelContext?.channelId
                ) {
                    continue
                }
                if (picked.isNotEmpty() && chars + cand.content.length > MICRO_BATCH_MAX_CHARS) {
                    break
                }
                picked.add(cand)
                chars += cand.content.length
                iter.remove()
            }
            if (pendingBatchQueue.isNotEmpty() && batchFlushJob == null) {
                batchFlushJob = translationScope.launch(Dispatchers.IO) {
                    delay(MICRO_BATCH_WINDOW_MS)
                    flushAutoBatchQueue()
                }
            }
            picked
        }
        if (batch.isEmpty()) return

        // Deduplicate identical messages in the same batch (e.g. spam / repeated reactions) to save tokens
        val groupedByCacheKey = batch.groupBy { it.cacheKey }
        val uniqueItems = groupedByCacheKey.values.map { it.first() }

        if (uniqueItems.size == 1) {
            val only = uniqueItems.first()
            val duplicates = groupedByCacheKey[only.cacheKey].orEmpty().drop(1)
            runSingleTranslation(
                messageId = only.messageId,
                content = only.content,
                engine = ENGINE_AI_API,
                targetLang = only.targetLang,
                baseUrl = only.baseUrl,
                apiKey = only.apiKey,
                model = only.model,
                style = only.style,
                customPrompt = only.customPrompt,
                channelContext = only.channelContext,
                recentContextLines = only.recentContextLines,
                cacheKey = only.cacheKey,
                silentError = true,
                duplicateMessageIds = duplicates.map { it.messageId }
            )
            return
        }

        val first = uniqueItems.first()
        val indexedInputs = uniqueItems.mapIndexed { idx, it -> (idx + 1).toString() to it.content }
        val sharedRecent = uniqueItems.flatMap { it.recentContextLines }.distinct().take(3)
        val matchedGlossary = AiTranslationService.matchGlossaryForTexts(
            settingsStore.aiTranslateGlossary,
            uniqueItems.map { it.content }
        )

        val batchResult = try {
            semaphore.withPermit {
                AiTranslationService.translateBatch(
                    items = indexedInputs,
                    baseUrl = first.baseUrl,
                    apiKey = first.apiKey,
                    model = first.model,
                    targetLang = first.targetLang,
                    style = first.style,
                    customPrompt = first.customPrompt,
                    channelContext = first.channelContext,
                    recentContextLines = sharedRecent,
                    matchedGlossary = matchedGlossary,
                    disableThinking = settingsStore.aiTranslateDisableThinking
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            platformSynchronized(lock) {
                batch.forEach { item ->
                    val itemHash = item.content.hashCode()
                    val expected = latestContentHashByMessage[item.messageId]
                    if (expected == null || expected == itemHash) {
                        processedMessageSignature.remove(item.messageId)
                        messageStates[item.messageId]?.let { st ->
                            if (st.value is AiTranslationState.Loading) st.value = AiTranslationState.Idle
                        }
                    }
                }
            }
            throw e
        }

        if (batchResult.isSuccess) {
            val map = batchResult.getOrThrow()
            var anyCached = false
            val missing = mutableListOf<PendingAutoBatchItem>()
            platformSynchronized(lock) {
                uniqueItems.forEachIndexed { idx, rep ->
                    val translated = map[(idx + 1).toString()]
                    val allMatching = groupedByCacheKey[rep.cacheKey].orEmpty()
                    if (!translated.isNullOrBlank()) {
                        putCacheLocked(rep.cacheKey, translated, rep.model)
                        allMatching.forEach { item ->
                            val itemHash = item.content.hashCode()
                            val expected = latestContentHashByMessage[item.messageId]
                            if (expected == null || expected == itemHash) {
                                failedAutoRetryAfter.remove(item.messageId)
                                val state = messageStates.getOrPut(item.messageId) { mutableStateOf(AiTranslationState.Idle) }
                                state.value = AiTranslationState.Translated(
                                    text = translated,
                                    model = item.model,
                                    hidden = false,
                                    sourceContentHash = itemHash
                                )
                            }
                        }
                        anyCached = true
                    } else {
                        missing.addAll(allMatching)
                    }
                }
            }
            if (anyCached) schedulePersistCache()
            missing.forEach { item ->
                translationScope.launch(Dispatchers.IO) {
                    runSingleTranslation(
                        messageId = item.messageId,
                        content = item.content,
                        engine = ENGINE_AI_API,
                        targetLang = item.targetLang,
                        baseUrl = item.baseUrl,
                        apiKey = item.apiKey,
                        model = item.model,
                        style = item.style,
                        customPrompt = item.customPrompt,
                        channelContext = item.channelContext,
                        recentContextLines = item.recentContextLines,
                        cacheKey = item.cacheKey,
                        silentError = true
                    )
                }
            }
        } else {
            val err = batchResult.exceptionOrNull()
            val now = getCurrentTimeMillis()
            if (err is BatchFormatException) {
                // Only fall back to individual requests when HTTP 2xx returned unparseable batch JSON
                uniqueItems.forEach { item ->
                    val duplicates = groupedByCacheKey[item.cacheKey].orEmpty().drop(1)
                    translationScope.launch(Dispatchers.IO) {
                        runSingleTranslation(
                            messageId = item.messageId,
                            content = item.content,
                            engine = ENGINE_AI_API,
                            targetLang = item.targetLang,
                            baseUrl = item.baseUrl,
                            apiKey = item.apiKey,
                            model = item.model,
                            style = item.style,
                            customPrompt = item.customPrompt,
                            channelContext = item.channelContext,
                            recentContextLines = item.recentContextLines,
                            cacheKey = item.cacheKey,
                            silentError = true,
                            duplicateMessageIds = duplicates.map { it.messageId }
                        )
                    }
                }
            } else {
                // Auth / 404 / 429 / network failure: do NOT explode into N failing single calls!
                val cooldownMs = if (err is TranslationRateLimitedException) {
                    err.retryAfterSeconds * 1000L
                } else {
                    AUTO_RETRY_COOLDOWN_MS
                }
                platformSynchronized(lock) {
                    if (err is TranslationRateLimitedException) {
                        rateLimitUntilEpochMs = maxOf(rateLimitUntilEpochMs, now + cooldownMs)
                    }
                    batch.forEach { item ->
                        val itemHash = item.content.hashCode()
                        val expected = latestContentHashByMessage[item.messageId]
                        if (expected == null || expected == itemHash) {
                            processedMessageSignature.remove(item.messageId)
                            if (err !is TranslationRateLimitedException) failedAutoRetryAfter[item.messageId] = now + cooldownMs
                            val state = messageStates.getOrPut(item.messageId) { mutableStateOf(AiTranslationState.Idle) }
                            state.value = AiTranslationState.Error(err?.message ?: "翻译失败", silent = true)
                        }
                    }
                }
            }
        }
    }

    private suspend fun runSingleTranslation(
        messageId: String,
        content: String,
        engine: String,
        targetLang: String,
        baseUrl: String,
        apiKey: String,
        model: String,
        style: TranslationStyle,
        customPrompt: String,
        channelContext: ChannelTranslationContext?,
        recentContextLines: List<String>,
        cacheKey: String,
        silentError: Boolean,
        duplicateMessageIds: List<String> = emptyList(),
    ) {
        val allIds = if (duplicateMessageIds.isEmpty()) listOf(messageId) else listOf(messageId) + duplicateMessageIds
        val matchedGlossary = if (engine == ENGINE_AI_API) {
            AiTranslationService.matchGlossaryForTexts(settingsStore.aiTranslateGlossary, listOf(content))
        } else {
            emptyList()
        }
        val contentHash = content.hashCode()
        val result = try {
            semaphore.withPermit {
                if (engine == ENGINE_FREE_GOOGLE) {
                    AiTranslationService.translateFreeGoogle(text = content, targetLang = targetLang)
                } else {
                    AiTranslationService.translate(
                        text = content,
                        baseUrl = baseUrl,
                        apiKey = apiKey,
                        model = model,
                        targetLang = targetLang,
                        style = style,
                        customPrompt = customPrompt,
                        channelContext = channelContext,
                        recentContextLines = recentContextLines,
                        matchedGlossary = matchedGlossary,
                        disableThinking = settingsStore.aiTranslateDisableThinking
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            platformSynchronized(lock) {
                allIds.forEach { id ->
                    val expected = latestContentHashByMessage[id]
                    if (expected == null || expected == contentHash) {
                        processedMessageSignature.remove(id)
                        messageStates[id]?.let { st ->
                            if (st.value is AiTranslationState.Loading) st.value = AiTranslationState.Idle
                        }
                    }
                }
            }
            throw e
        }
        var shouldPersist = false
        val now = getCurrentTimeMillis()
        platformSynchronized(lock) {
            result.fold(
                onSuccess = { translated ->
                    putCacheLocked(cacheKey, translated, model)
                    allIds.forEach { id ->
                        val expected = latestContentHashByMessage[id]
                        if (expected == null || expected == contentHash) {
                            failedAutoRetryAfter.remove(id)
                            val state = messageStates.getOrPut(id) { mutableStateOf(AiTranslationState.Idle) }
                            state.value = AiTranslationState.Translated(
                                text = translated,
                                model = model,
                                hidden = false,
                                sourceContentHash = contentHash
                            )
                        }
                    }
                    shouldPersist = true
                },
                onFailure = { err ->
                    if (engine == ENGINE_AI_API && err is TranslationRateLimitedException) {
                        rateLimitUntilEpochMs = maxOf(rateLimitUntilEpochMs, now + err.retryAfterSeconds * 1000L)
                    }
                    allIds.forEach { id ->
                        val expected = latestContentHashByMessage[id]
                        if (expected == null || expected == contentHash) {
                            processedMessageSignature.remove(id)
                            val state = messageStates.getOrPut(id) { mutableStateOf(AiTranslationState.Idle) }
                            if (silentError) {
                                if (err !is TranslationRateLimitedException) {
                                    failedAutoRetryAfter[id] = now + AUTO_RETRY_COOLDOWN_MS
                                }
                                state.value = AiTranslationState.Error(err.message ?: "翻译失败", silent = true)
                            } else {
                                state.value = AiTranslationState.Error(err.message ?: "翻译失败", silent = false)
                            }
                        }
                    }
                }
            )
        }
        if (shouldPersist) schedulePersistCache()
    }

    private fun trimObservedStatesLocked() {
        val overflow = messageStates.size - MAX_OBSERVED_MESSAGES
        if (overflow <= 0) return
        val iterator = messageStates.keys.iterator()
        var removed = 0
        while (iterator.hasNext() && removed < overflow) {
            val key = iterator.next()
            iterator.remove()
            processedMessageSignature.remove(key)
            latestContentHashByMessage.remove(key)
            failedAutoRetryAfter.remove(key)
            removed++
        }
    }
}
