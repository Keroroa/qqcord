package me.lampu.lampcord.shared.state

import androidx.compose.runtime.mutableStateListOf
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.lampu.lampcord.shared.settings.Settings

class FavoritesStore(private val json: Json) {

    val favoriteChannelIds = mutableStateListOf<String>()
    private var activeAccountId: String? = null

    private fun prefKey(accountId: String): String = "favorite_channels_v2_$accountId"

    fun setActiveAccount(accountId: String?) {
        val clean = accountId?.trim()?.takeIf { it.isNotEmpty() }
        if (activeAccountId == clean && favoriteChannelIds.isNotEmpty()) return
        activeAccountId = clean
        favoriteChannelIds.clear()
        if (clean == null) return
        try {
            var stored = Settings.shared.getRawString(prefKey(clean), "")
            if (stored.isBlank()) {
                val migratedOwner = Settings.shared.getRawString("qq_v1_prefs_migrated_owner", "")
                if (migratedOwner.isBlank() || migratedOwner == clean) {
                    val legacy = Settings.shared.favoriteChannelsJson
                    if (legacy.isNotBlank() && legacy != "[]") {
                        stored = legacy
                        Settings.shared.putRawString(prefKey(clean), stored)
                    }
                }
            }
            if (stored.isNotBlank()) {
                favoriteChannelIds.addAll(json.decodeFromString<List<String>>(stored).distinct())
            }
        } catch (_: Exception) {
        }
    }

    fun clearInMemory() {
        activeAccountId = null
        favoriteChannelIds.clear()
    }

    fun isFavorite(channelId: String): Boolean = channelId in favoriteChannelIds

    fun toggle(channelId: String) {
        if (isFavorite(channelId)) remove(channelId) else add(channelId)
    }

    fun add(channelId: String) {
        if (favoriteChannelIds.contains(channelId)) return
        favoriteChannelIds.add(channelId)
        persist()
    }

    fun remove(channelId: String) {
        if (favoriteChannelIds.remove(channelId)) persist()
    }

    fun clear() {
        favoriteChannelIds.clear()
        persist()
    }

    private fun persist() {
        val accountId = activeAccountId ?: return
        Settings.shared.putRawString(prefKey(accountId), json.encodeToString(favoriteChannelIds.toList()))
    }
}
