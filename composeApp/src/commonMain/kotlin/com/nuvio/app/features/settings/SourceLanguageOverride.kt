package com.nuvio.app.features.settings

import com.nuvio.app.features.streams.StreamLinkCacheStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * WatchParty: DE/EN per title. A title can be switched to German or English sources without
 * touching the app language or the device-wide source language. The choice is kept only on this
 * device (never synced) and applies to every reader of the source language while that title is
 * the active one (stream search, plugin choice, smart selection, stream-link cache, audio).
 */
object SourceLanguageOverride {
    private const val STORAGE_KEY = "watchparty_source_language_override_v1"
    private val json = Json { ignoreUnknownKeys = true }

    private val _overrides = MutableStateFlow<Map<String, SourceLanguageMode>>(emptyMap())
    val overrides: StateFlow<Map<String, SourceLanguageMode>> = _overrides.asStateFlow()

    /** The title the user is looking at or playing; readers without an id use it. */
    @kotlin.concurrent.Volatile
    var activeContentId: String? = null
        private set

    private var loaded = false

    fun setActiveContent(contentId: String?) {
        activeContentId = contentId?.trim()?.takeIf { it.isNotBlank() }
    }

    /** The override for [contentId] (a meta id or an episode id like `tt123:1:2`), or null. */
    fun modeFor(contentId: String?): SourceLanguageMode? {
        val id = contentId?.trim()?.takeIf { it.isNotBlank() } ?: return null
        ensureLoaded()
        return matchOverride(_overrides.value, id)
    }

    fun set(metaId: String, mode: SourceLanguageMode?) {
        val id = metaId.trim().takeIf { it.isNotBlank() } ?: return
        ensureLoaded()
        val next = _overrides.value.toMutableMap()
        if (mode == null) next.remove(id) else next[id] = mode
        _overrides.value = next
        persist(next)
    }

    /**
     * The mode the DE/EN chip toggles to: from German (or "both" with a German app) to English,
     * otherwise to German. Returns null when the toggle lands on the device setting again, so the
     * override is cleared instead of stored.
     */
    fun toggledMode(current: SourceLanguageMode, deviceMode: SourceLanguageMode): SourceLanguageMode? {
        val next = if (current == SourceLanguageMode.ENGLISH_ONLY) {
            SourceLanguageMode.GERMAN_ONLY
        } else {
            SourceLanguageMode.ENGLISH_ONLY
        }
        return next.takeIf { it != deviceMode }
    }

    internal fun matchOverride(map: Map<String, SourceLanguageMode>, id: String): SourceLanguageMode? {
        map[id]?.let { return it }
        // Episode ids carry the meta id as prefix: "tt0944947:1:2", "tmdb:1399:1:2".
        return map.entries.firstOrNull { (key, _) -> id.startsWith("$key:") }?.value
    }

    internal fun encode(map: Map<String, SourceLanguageMode>): String =
        JsonObject(map.mapValues { JsonPrimitive(it.value.code) }).toString()

    internal fun decode(raw: String?): Map<String, SourceLanguageMode> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.parseToJsonElement(raw).jsonObject.mapNotNull { (key, value) ->
                SourceLanguageMode.fromCodeOrNull(value.jsonPrimitive.content)?.let { key to it }
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val raw = runCatching { StreamLinkCacheStorage.loadEntry(STORAGE_KEY) }.getOrNull()
        _overrides.value = decode(raw)
    }

    private fun persist(map: Map<String, SourceLanguageMode>) {
        runCatching {
            if (map.isEmpty()) {
                StreamLinkCacheStorage.removeEntry(STORAGE_KEY)
            } else {
                StreamLinkCacheStorage.saveEntry(STORAGE_KEY, encode(map))
            }
        }
    }
}
