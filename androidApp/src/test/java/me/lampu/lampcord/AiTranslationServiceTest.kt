package me.lampu.lampcord

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import me.lampu.lampcord.shared.state.AiProviderImport
import me.lampu.lampcord.shared.state.GoogleTranslationGate
import me.lampu.lampcord.shared.state.TranslationRateLimitedException
import me.lampu.lampcord.shared.state.AiTranslationService
import me.lampu.lampcord.shared.state.ChannelTranslationContext
import me.lampu.lampcord.shared.state.TranslationStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiTranslationServiceTest {

    @Test
    fun importsLabeledProviderAndNormalizesSecureUrlsWithoutExposingCredentials() {
        val candidate = requireNotNull(AiProviderImport.parse("Workbuddy2API\nhttp://proxy.example.com/v1/\nkey：example_--test-token"))
        assertEquals("https://proxy.example.com/v1", candidate.baseUrl)
        assertEquals("example_--test-token", candidate.apiKey)
        assertFalse(candidate.toString().contains(candidate.apiKey))
        assertEquals("https://proxy.example.com/v1/models", AiTranslationService.resolveModelsUrl(candidate.baseUrl))
        assertEquals("https://proxy.example.com/v1/chat/completions", AiTranslationService.resolveChatCompletionsUrl("http://proxy.example.com/v1/models"))
        assertEquals("http://127.0.0.1:11434/v1/models", AiTranslationService.resolveModelsUrl("http://127.0.0.1:11434"))
        assertEquals("example_token", AiProviderImport.parse("Base URL: https://example.org/v1 API Key: Bearer example_token")?.apiKey)
        assertEquals("example_token", AiProviderImport.parse("Workbuddy2API\nhttp://proxy.example.com/v1\nkey：example_token模型提供商")?.apiKey)
    }

    @Test
    fun rejectsAmbiguousImportsAndUrlCredentials() {
        assertNull(AiProviderImport.parse("https://one.example/v1\nhttps://two.example/v1\nkey: token"))
        assertNull(AiProviderImport.parse("https://one.example/v1\nkey: token\nkey: different"))
        assertNull(AiProviderImport.parse("https://name:pw@example.org/v1\nkey: token"))
        assertNull(AiProviderImport.parse("https://example.org/v1?key=secret\nkey: token"))
        assertNull(AiProviderImport.parse("https://example.org/v1"))
    }

    @Test
    fun googleQueueStopsOn429AndRespectsLongRetryAfter() = runBlocking {
        var now = 10_000L
        val gate = GoogleTranslationGate({ now }, { now += it })
        var requests = 0
        val responses = List(6) {
            async {
                gate.execute {
                    requests++
                    yield()
                    Result.failure(TranslationRateLimitedException(120, "mock 429"))
                }
            }
        }.awaitAll()
        assertEquals(1, requests)
        assertTrue(responses.all { (it.exceptionOrNull() as TranslationRateLimitedException).retryAfterSeconds == 120L })
        now += 119_500L
        val blocked = gate.execute { error("must not issue another request") }
        assertEquals(1L, (blocked.exceptionOrNull() as TranslationRateLimitedException).retryAfterSeconds)
        now += 500L
        assertEquals("ok", gate.execute { Result.success("ok") }.getOrThrow())
    }

    @Test
    fun googleQueueSpacesRequestsAndResetsBackoffAfterSuccess() = runBlocking {
        var now = 0L
        val gate = GoogleTranslationGate({ now }, { now += it })
        suspend fun limited(): Long {
            val result = gate.execute { Result.failure(TranslationRateLimitedException(0L, "mock 429")) }
            return (result.exceptionOrNull() as TranslationRateLimitedException).retryAfterSeconds
        }
        assertEquals(120L, gate.retrySeconds("120"))
        assertEquals(90L, gate.retrySeconds("Thu, 01 Jan 1970 00:01:30 GMT"))
        assertEquals(0L, gate.retrySeconds(null))
        assertEquals(0L, gate.retrySeconds("bad header"))
        assertEquals(30L, limited())
        now += 30_000L
        assertEquals(60L, limited())
        now += 60_000L
        gate.execute { Result.success("ok") }
        assertEquals(30L, limited())
        assertEquals(90_750L, now)
    }

    @Test
    fun resolvesOpenAiCompatibleBaseUrlsCorrectly() {
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            AiTranslationService.resolveChatCompletionsUrl("https://api.deepseek.com")
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            AiTranslationService.resolveChatCompletionsUrl("https://api.deepseek.com/v1/")
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            AiTranslationService.resolveChatCompletionsUrl("https://generativelanguage.googleapis.com/v1beta/openai")
        )
        assertEquals(
            "https://custom.example.com/api/chat/completions",
            AiTranslationService.resolveChatCompletionsUrl("https://custom.example.com/api/chat/completions")
        )
    }

    @Test
    fun detectsWhenMessagesNeedChineseTranslation() {
        assertTrue(AiTranslationService.needsChineseTranslation("Hello everyone, how are you doing today?"))
        assertTrue(AiTranslationService.needsChineseTranslation("おはようございます！今日もよろしく"))
        assertTrue(AiTranslationService.needsChineseTranslation("안녕하세요 반갑습니다"))
        assertTrue(AiTranslationService.needsChineseTranslation("Check this out <@123456> https://example.com"))

        assertFalse(AiTranslationService.needsChineseTranslation("今天晚上一起开黑吗？"))
        assertFalse(AiTranslationService.needsChineseTranslation("好的 ok 没问题，马上上线"))
        assertFalse(AiTranslationService.needsChineseTranslation("https://discord.gg/abc123"))
        assertFalse(AiTranslationService.needsChineseTranslation("<@123456789> <:pepe:99999>"))
        assertFalse(AiTranslationService.needsChineseTranslation("123456789"))
        assertFalse(AiTranslationService.needsChineseTranslation("a"))
    }

    @Test
    fun parsesOpenAiResponsesAndStripsReasoningBlocks() {
        val normalJson = """
            {
              "choices": [
                {
                  "message": {
                    "role": "assistant",
                    "content": "你好，很高兴认识你！"
                  }
                }
              ]
            }
        """.trimIndent()
        val normal = AiTranslationService.parseCompletionResponse(normalJson)
        assertTrue(normal.isSuccess)
        assertEquals("你好，很高兴认识你！", normal.getOrNull())

        val thinkJson = """
            {
              "choices": [
                {
                  "message": {
                    "role": "assistant",
                    "content": "<think>Let me translate this naturally.</think>\n早上好，祝你今天愉快！"
                  }
                }
              ]
            }
        """.trimIndent()
        val think = AiTranslationService.parseCompletionResponse(thinkJson)
        assertTrue(think.isSuccess)
        assertEquals("早上好，祝你今天愉快！", think.getOrNull())

        val errorJson = """
            {
              "error": {
                "message": "Incorrect API key provided"
              }
            }
        """.trimIndent()
        val err = AiTranslationService.parseCompletionResponse(errorJson)
        assertTrue(err.isFailure)
        assertTrue(err.exceptionOrNull()?.message?.contains("Incorrect API key") == true)
    }

    @Test
    fun parsesFreeGoogleTranslateResponseAndMapsTargetLanguage() {
        val gtxJson = """
            [[["你好，世界！","Hello, world!",null,null,10],["很高兴认识你。","Nice to meet you.",null,null,10]],null,"en"]
        """.trimIndent()
        val res = AiTranslationService.parseGoogleTranslateResponse(gtxJson)
        assertTrue(res.isSuccess)
        assertEquals("你好，世界！很高兴认识你。", res.getOrNull())

        assertEquals("zh-CN", AiTranslationService.mapTargetLangToGoogleCode("简体中文"))
        assertEquals("zh-TW", AiTranslationService.mapTargetLangToGoogleCode("繁体中文"))
        assertEquals("en", AiTranslationService.mapTargetLangToGoogleCode("English"))
    }

    @Test
    fun buildsOutgoingEnglishPromptPreservingDiscordSyntax() {
        val prompt = AiTranslationService.buildOutgoingEnglishSystemPrompt()
        assertTrue(prompt.contains("English"))
        assertTrue(prompt.contains("<@123>"))
        assertTrue(prompt.contains("ONLY the translated English"))
    }

    @Test
    fun masksAndRestoresDiscordTokensAcrossTranslation() {
        val raw = "Hey <@123456> check `git status` and <:pepe_cry:999> at https://discord.com/app"
        val masked = AiTranslationService.maskDiscordTokens(raw)
        assertFalse(masked.maskedText.contains("<@123456>"))
        assertFalse(masked.maskedText.contains("<:pepe_cry:999>"))
        assertFalse(masked.maskedText.contains("git status"))
        assertEquals(4, masked.placeholders.size)

        // Simulate translator adding spaces around placeholders
        val simulatedTranslated = masked.maskedText
            .replace("Hey", "嘿")
            .replace("check", "看一下")
            .replace("⟦0⟧", "⟦ 0 ⟧")
        val restored = AiTranslationService.unmaskDiscordTokens(simulatedTranslated, masked.placeholders)
        assertTrue(restored.contains("<@123456>"))
        assertTrue(restored.contains("`git status`"))
        assertTrue(restored.contains("<:pepe_cry:999>"))
        assertTrue(restored.contains("https://discord.com/app"))
    }

    @Test
    fun skipsShortSlangAndParsesBatchJsonResponses() {
        assertFalse(AiTranslationService.needsTranslation("gg", "简体中文"))
        assertFalse(AiTranslationService.needsTranslation("lol", "简体中文"))
        assertTrue(AiTranslationService.needsTranslation("今天晚上一起开黑吗？", "English"))
        assertFalse(AiTranslationService.needsTranslation("Hello everyone, let's play tonight!", "English"))

        val batchRaw = "```json\n{\"1\": \"你好世界\", \"2\": \"明天见\"}\n```"
        val parsed = AiTranslationService.parseBatchTranslationMap(batchRaw)
        assertEquals(2, parsed.size)
        assertEquals("你好世界", parsed["1"])
        assertEquals("明天见", parsed["2"])
    }

    @Test
    fun detectsChannelStyleAutomaticallyFromGuildAndChannelMetadata() {
        assertEquals(
            TranslationStyle.TECH,
            AiTranslationService.detectChannelStyle(
                ChannelTranslationContext(guildName = "ComfyUI", channelName = "bug-reports", channelTopic = "Python API errors")
            )
        )
        assertEquals(
            TranslationStyle.GAMING,
            AiTranslationService.detectChannelStyle(
                ChannelTranslationContext(guildName = "Valorant CN", channelName = "lfg-ranked", channelTopic = "Squad up")
            )
        )
        assertEquals(
            TranslationStyle.FORMAL,
            AiTranslationService.detectChannelStyle(
                ChannelTranslationContext(guildName = "Cool Community", channelName = "news", channelType = 5)
            )
        )
        assertEquals(
            TranslationStyle.CASUAL,
            AiTranslationService.detectChannelStyle(
                ChannelTranslationContext(guildName = "Friends", channelName = "general")
            )
        )
    }

    @Test
    fun matchesGlossaryOnDemandAndParsesDeepTranslationNotes() {
        val glossary = """
            cap=吹牛
            cooked=寄了
            LoRA=LoRA
        """.trimIndent()
        // "capability" must NOT false-match short ASCII term "cap"
        val noFalsePositive = AiTranslationService.matchGlossaryForTexts(glossary, listOf("Great capability in this model"))
        assertTrue(noFalsePositive.isEmpty())

        val matched = AiTranslationService.matchGlossaryForTexts(glossary, listOf("no cap we are cooked with this LoRA"))
        assertEquals(3, matched.size)

        val deep = AiTranslationService.parseDeepTranslationJson(
            """{"translation":"说真的，这波彻底寄了","note":"no cap=说真的，cooked=完蛋了/寄了"}"""
        )
        assertEquals("说真的，这波彻底寄了", deep?.translation)
        assertEquals("no cap=说真的，cooked=完蛋了/寄了", deep?.note)
    }

    @Test
    fun parsesAndMergesExtractedGlossaryAndDisablesThinkingPerProvider() {
        val raw = """
            ```json
            [
              {"term": "cooked", "translation": "寄了", "reason": "群聊黑话"},
              {"term": "LoRA", "translation": "LoRA", "reason": "微调模型缩写"},
              {"term": "cooked", "translation": "重复项", "reason": "应去重"}
            ]
            ```
        """.trimIndent()
        val parsed = AiTranslationService.parseExtractedGlossaryJson(raw)
        assertEquals(2, parsed.size)
        assertEquals("cooked", parsed[0].term)
        assertEquals("寄了", parsed[0].translation)

        val (merged, added) = AiTranslationService.mergeGlossaryEntries("LoRA=LoRA", parsed)
        assertEquals(1, added)
        assertTrue(merged.contains("cooked=寄了"))
        assertTrue(merged.contains("LoRA=LoRA"))

        val geminiPayload = AiTranslationService.buildChatCompletionPayloadJson(
            endpoint = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            model = "gemini-2.5-flash",
            systemPrompt = "sys",
            text = "hi",
            temperature = 0.3,
            disableThinking = true
        )
        assertTrue(geminiPayload.contains("\"reasoning_effort\":\"none\""))

        val geminiProPayload = AiTranslationService.buildChatCompletionPayloadJson(
            endpoint = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            model = "gemini-2.5-pro",
            systemPrompt = "sys",
            text = "hi",
            temperature = 0.3,
            disableThinking = true
        )
        assertTrue(geminiProPayload.contains("\"reasoning_effort\":\"low\""))

        val openRouterPayload = AiTranslationService.buildChatCompletionPayloadJson(
            endpoint = "https://openrouter.ai/api/v1/chat/completions",
            model = "google/gemini-2.5-flash",
            systemPrompt = "sys",
            text = "hi",
            temperature = 0.3,
            disableThinking = true
        )
        assertTrue(openRouterPayload.contains("\"enabled\":false"))

        val siliconPayload = AiTranslationService.buildChatCompletionPayloadJson(
            endpoint = "https://api.siliconflow.cn/v1/chat/completions",
            model = "Qwen/Qwen3-32B",
            systemPrompt = "sys",
            text = "hi",
            temperature = 0.3,
            disableThinking = true
        )
        assertTrue(siliconPayload.contains("\"enable_thinking\":false"))

        // Non-thinking Qwen2.5 on SiliconFlow must NOT receive enable_thinking
        val qwen25Payload = AiTranslationService.buildChatCompletionPayloadJson(
            endpoint = "https://api.siliconflow.cn/v1/chat/completions",
            model = "Qwen/Qwen2.5-7B-Instruct",
            systemPrompt = "sys",
            text = "hi",
            temperature = 0.3,
            disableThinking = true
        )
        assertFalse(qwen25Payload.contains("enable_thinking"))

        // Volcengine / GLM-4.5 uses thinking.type=disabled
        val glmPayload = AiTranslationService.buildChatCompletionPayloadJson(
            endpoint = "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            model = "glm-4.5",
            systemPrompt = "sys",
            text = "hi",
            temperature = 0.3,
            disableThinking = true
        )
        assertTrue(glmPayload.contains("\"type\":\"disabled\""))

        // OpenAI o3-mini must omit temperature and use reasoning_effort=low
        val o3Payload = AiTranslationService.buildChatCompletionPayloadJson(
            endpoint = "https://api.openai.com/v1/chat/completions",
            model = "o3-mini",
            systemPrompt = "sys",
            text = "hi",
            temperature = 0.3,
            disableThinking = true
        )
        assertFalse(o3Payload.contains("temperature"))
        assertTrue(o3Payload.contains("\"reasoning_effort\":\"low\""))

        val deepseekPayload = AiTranslationService.buildChatCompletionPayloadJson(
            endpoint = "https://api.deepseek.com/v1/chat/completions",
            model = "deepseek-chat",
            systemPrompt = "sys",
            text = "hi",
            temperature = 0.3,
            disableThinking = true
        )
        assertFalse(deepseekPayload.contains("enable_thinking"))
        assertFalse(deepseekPayload.contains("reasoning_effort"))
    }

    @Test
    fun resolvesAndParsesModelsEndpointAndStripsOrphanThinkAndRespectsGlossaryBoundaries() {
        assertEquals(
            "https://api.deepseek.com/v1/models",
            AiTranslationService.resolveModelsUrl("https://api.deepseek.com")
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/models",
            AiTranslationService.resolveModelsUrl("https://generativelanguage.googleapis.com/v1beta/openai")
        )
        val modelsJson = """
            {"data":[
              {"id":"text-embedding-3-small"},
              {"id":"models/gemini-2.5-flash"},
              {"id":"gpt-4o-mini"},
              {"id":"claude-3-5-sonnet"}
            ]}
        """.trimIndent()
        val parsed = AiTranslationService.parseModelsResponse(modelsJson)
        assertEquals(3, parsed.size)
        assertFalse(parsed.any { it.contains("embedding") })
        assertTrue(parsed.contains("gemini-2.5-flash"))

        assertEquals(
            "你好，世界！",
            AiTranslationService.stripReasoningBlocks("Let me analyze this carefully...</think>\n你好，世界！")
        )

        // Glossary with colon inside term must split on '=' first
        val colonGlossary = AiTranslationService.parseGlossary("re:zero=从零开始\nbased=硬核")
        assertEquals("re:zero", colonGlossary[0].first)
        assertEquals("从零开始", colonGlossary[0].second)
        // "based" (5 letters) must NOT match inside "turn-based" -> actually hyphen is non-word, check "database"
        assertTrue(AiTranslationService.matchGlossaryForTexts("based=硬核", listOf("Check the database schema")).isEmpty())
    }

    @Test
    fun v151FixesNonV1EndpointsPlaceholdersSiliconFlowAndBatchNonPrimitive() {
        // P0: Volcengine /api/v3 and Zhipu /api/paas/v4 must NOT get /v1 appended
        assertEquals(
            "https://ark.cn-beijing.volces.com/api/v3/chat/completions",
            AiTranslationService.resolveChatCompletionsUrl("https://ark.cn-beijing.volces.com/api/v3")
        )
        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/models",
            AiTranslationService.resolveModelsUrl("https://open.bigmodel.cn/api/paas/v4")
        )
        assertEquals(
            "https://dashscope.aliyuncs.com/compatible-mode/chat/completions",
            AiTranslationService.resolveChatCompletionsUrl("https://dashscope.aliyuncs.com/compatible-mode")
        )

        // P1: Google Translate turning ⟦0⟧ into 【0】 or [0] must still unmask cleanly
        val masked = AiTranslationService.maskDiscordTokens("Check https://example.com and <@123456>!")
        assertEquals("查看 https://example.com 和 <@123456>！", AiTranslationService.unmaskDiscordTokens("查看 【0】 和 [1]！", masked.placeholders))

        // Opt: pure link/emoji message after masking has no translatable content
        val linkOnly = AiTranslationService.maskDiscordTokens("https://example.com <:pepe:123456>")
        assertFalse(AiTranslationService.hasTranslatableContentAfterMasking(linkOnly.maskedText))

        // P1: SiliconFlow GLM uses enable_thinking=false rather than thinking.type
        val sfPayload = AiTranslationService.buildChatCompletionPayloadJson(
            endpoint = "https://api.siliconflow.cn/v1/chat/completions",
            model = "THUDM/GLM-4.5-Air",
            systemPrompt = "sys",
            text = "hello",
            temperature = 0.3,
            disableThinking = true
        )
        assertTrue(sfPayload.contains("\"enable_thinking\":false"))
        assertFalse(sfPayload.contains("\"type\":\"disabled\""))

        // P1: parseBatchTranslationMap must ignore non-primitive metadata fields instead of throwing
        val batchMap = AiTranslationService.parseBatchTranslationMap(
            """{"1":"你好","meta":{"tokens":42},"2":"世界"}"""
        )
        assertEquals("你好", batchMap["1"])
        assertEquals("世界", batchMap["2"])
        assertEquals(2, batchMap.size)

        // Local Ollama/LM Studio detection
        assertTrue(AiTranslationService.isLocalEndpoint("http://192.168.1.50:11434/v1"))
        assertFalse(AiTranslationService.isLocalEndpoint("https://api.openai.com/v1"))
    }

    @Test
    fun v160ParsesChatSummaryBulletsAndSmartRepliesSafely() {
        val idMap = mapOf(1 to "100001", 3 to "100003")
        val rawSummary = """
            ```json
            [
              {"category":"提及你","summary":"Alice 问今晚几点开黑","idx":1},
              {"category":"核心结论","summary":"决定先升级到 v1.6.0 再测试","idx":3},
              {"category":"忽略无效","summary":"无序号条目","idx":99}
            ]
            ```
        """.trimIndent()
        val bullets = AiTranslationService.parseChatSummaryJson(rawSummary, idMap)
        assertEquals(3, bullets.size)
        assertEquals("提及你", bullets[0].category)
        assertEquals("100001", bullets[0].messageId)
        assertEquals("100003", bullets[1].messageId)
        assertNull(bullets[2].messageId)

        val fallbackBullets = AiTranslationService.parseChatSummaryJson("- 第一条要点\n- 第二条总结内容", idMap)
        assertEquals(2, fallbackBullets.size)
        assertEquals("第一条要点", fallbackBullets[0].summary)

        val rawReplies = """
            ```json
            [
              {"tone":"赞同跟进","reply":"Sounds great, count me in!","zh":"听起来很棒，算我一个！"},
              {"tone":"礼貌追问","reply":"What time works best for everyone?","zh":"大家几点最方便？"},
              {"tone":"委婉婉拒","reply":"Wish I could, maybe next round!","zh":"我也想去，下次一定！"}
            ]
            ```
        """.trimIndent()
        val replies = AiTranslationService.parseSmartRepliesJson(rawReplies)
        assertEquals(3, replies.size)
        assertEquals("赞同跟进", replies[0].tone)
        assertEquals("Sounds great, count me in!", replies[0].reply)
        assertEquals("听起来很棒，算我一个！", replies[0].zhMeaning)
    }
}
