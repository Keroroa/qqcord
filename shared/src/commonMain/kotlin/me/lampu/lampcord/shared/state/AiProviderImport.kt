package me.lampu.lampcord.shared.state

/** Deliberately not a data class: don't put the credential in a generated toString(). */
class AiProviderImport private constructor(val baseUrl: String, val apiKey: String) {
    companion object {
        private val urlPattern = Regex("""https?://[^\s，,；;]+""", RegexOption.IGNORE_CASE)
        private val keyPattern = Regex(
            """(?:^|[\s,，;；])(?:api[ _-]?)?(?:key|密钥)\s*[:：=]\s*(?:Bearer\s+)?([A-Za-z0-9._~+/=-]+)(?=$|[\s，,；;]|模型提供商)""",
            RegexOption.IGNORE_CASE
        )
        private val endpoint = Regex("""https?://[a-zA-Z0-9.-]+(?::\d{1,5})?(?:/[a-zA-Z0-9._~/-]*)?""", RegexOption.IGNORE_CASE)

        fun parse(text: String): AiProviderImport? {
            val url = urlPattern.findAll(text).singleOrNull()?.value ?: return null
            if (!endpoint.matches(url)) return null
            val key = keyPattern.findAll(text).singleOrNull()?.groupValues?.get(1) ?: return null
            val base = AiTranslationService.normalizeApiBaseUrl(url)
            if (!base.startsWith("https://", ignoreCase = true)) return null
            return AiProviderImport(base, key)
        }
    }
}
