package dev.vibecoder.lexiskeyboard

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

data class TemplateEntry(
    val id: Long,
    val text: String,
    val title: String = "",
)

/**
 * Persistent user-curated text templates stored strictly in Credential-Encrypted (CE) storage.
 *
 * Never mirrored to Device-Protected storage so personal addresses, emails, phone numbers,
 * or banking details stay protected during Direct Boot before first user unlock.
 */
class TemplateStore(
    private var storage: Storage? = null,
    private val maxTemplates: Int = MAX_TEMPLATES,
    private val maxTemplateChars: Int = MAX_TEMPLATE_CHARS,
) {
    interface Storage {
        fun read(): String?
        fun write(json: String)
    }

    private class PrefsStorage(
        private val prefs: SharedPreferences,
    ) : Storage {
        override fun read(): String? = prefs.getString(KEY_TEMPLATES_JSON, null)

        override fun write(json: String) {
            prefs.edit { putString(KEY_TEMPLATES_JSON, json) }
        }
    }

    private val items = ArrayList<TemplateEntry>()
    private var nextId: Long = 1L

    init {
        loadLocked()
    }

    val entries: List<TemplateEntry>
        @Synchronized get() = items.toList()

    val size: Int
        @Synchronized get() = items.size

    val canAddMore: Boolean
        @Synchronized get() = items.size < maxTemplates

    @Synchronized
    fun addTemplate(rawText: String, rawTitle: String = ""): TemplateEntry? {
        if (rawText.isBlank() || items.size >= maxTemplates) return null
        val entry = TemplateEntry(
            id = nextId++,
            text = capLength(rawText, maxTemplateChars),
            title = normalizeTitle(rawTitle),
        )
        items.add(0, entry)
        persistLocked()
        return entry
    }

    @Synchronized
    fun updateTemplate(id: Long, rawText: String, rawTitle: String = ""): Boolean {
        if (rawText.isBlank()) return false
        val idx = items.indexOfFirst { it.id == id }
        if (idx < 0) return false
        val updatedText = capLength(rawText, maxTemplateChars)
        val updatedTitle = normalizeTitle(rawTitle)
        if (items[idx].text != updatedText || items[idx].title != updatedTitle) {
            items[idx] = items[idx].copy(text = updatedText, title = updatedTitle)
            persistLocked()
        }
        return true
    }

    @Synchronized
    fun removeTemplate(id: Long): Pair<TemplateEntry, Int>? {
        val idx = items.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val removed = items.removeAt(idx)
        persistLocked()
        return removed to idx
    }

    @Synchronized
    fun restoreTemplate(entry: TemplateEntry, index: Int): Boolean {
        if (entry.text.isBlank() || items.size >= maxTemplates) return false
        if (items.any { it.id == entry.id }) return false
        val safeIndex = index.coerceIn(0, items.size)
        val restored = TemplateEntry(
            id = entry.id,
            text = capLength(entry.text, maxTemplateChars),
            title = normalizeTitle(entry.title),
        )
        items.add(safeIndex, restored)
        if (restored.id >= nextId) {
            nextId = restored.id + 1L
        }
        persistLocked()
        return true
    }

    @Synchronized
    fun moveTemplate(fromIndex: Int, toIndex: Int): Boolean {
        if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) {
            return false
        }
        val moved = items.removeAt(fromIndex)
        items.add(toIndex, moved)
        persistLocked()
        return true
    }

    @Synchronized
    fun attachStorage(newStorage: Storage): Boolean {
        if (storage != null) return false
        storage = newStorage
        loadLocked()
        return true
    }

    fun attachToContext(context: Context): Boolean {
        val prefs = credentialPrefsOrNull(context) ?: return false
        return attachStorage(PrefsStorage(prefs))
    }

    @Synchronized
    fun reloadFromStorage() {
        if (storage == null) return
        loadLocked()
    }

    private fun loadLocked() {
        val backing = storage ?: return
        items.clear()
        var maxSeenId = 0L
        val seenIds = HashSet<Long>()
        runCatching {
            val raw = backing.read()
            if (!raw.isNullOrBlank()) {
                val arr = JSONArray(raw)
                val limit = arr.length().coerceAtMost(maxTemplates)
                for (i in 0 until arr.length()) {
                    if (items.size >= limit) break
                    val obj = arr.optJSONObject(i) ?: continue
                    val text = obj.optString("text", "")
                    if (text.isBlank()) continue
                    var id = obj.optLong("id", 0L)
                    if (id <= 0L || !seenIds.add(id)) {
                        id = maxSeenId + 1L
                        seenIds.add(id)
                    }
                    if (id > maxSeenId) maxSeenId = id
                    val title = normalizeTitle(obj.optString("title", ""))
                    items.add(
                        TemplateEntry(
                            id = id,
                            text = capLength(text, maxTemplateChars),
                            title = title,
                        ),
                    )
                }
            }
        }
        nextId = maxOf(nextId, maxSeenId + 1L)
    }

    private fun persistLocked() {
        val backing = storage ?: return
        val arr = JSONArray()
        for (entry in items) {
            val obj = JSONObject()
                .put("id", entry.id)
                .put("text", entry.text)
            if (entry.title.isNotEmpty()) {
                obj.put("title", entry.title)
            }
            arr.put(obj)
        }
        runCatching { backing.write(arr.toString()) }
    }

    companion object {
        private const val PREFS_NAME = "lexis_templates"
        const val KEY_TEMPLATES_JSON = "templates_v1"
        const val MAX_TEMPLATES: Int = 50
        const val MAX_TEMPLATE_CHARS: Int = 4_000
        const val MAX_TITLE_CHARS: Int = 60

        fun normalizeTitle(rawTitle: String, maxChars: Int = MAX_TITLE_CHARS): String {
            if (rawTitle.isBlank()) return ""
            val collapsed = rawTitle.replace(WHITESPACE_REGEX, " ").trim()
            return capLength(collapsed, maxChars)
        }

        private val WHITESPACE_REGEX = Regex("\\s+")

        /**
         * Truncates [raw] to at most [maxChars] UTF-16 code units without splitting a trailing
         * surrogate pair (preventing unpaired high surrogates in XML SharedPreferences and commits).
         */
        fun capLength(raw: String, maxChars: Int = MAX_TEMPLATE_CHARS): String {
            if (raw.length <= maxChars) return raw
            if (maxChars <= 0) return ""
            val end = if (raw[maxChars - 1].isHighSurrogate()) maxChars - 1 else maxChars
            return raw.substring(0, end)
        }

        data class DragStepResult(
            val newOffsetY: Float,
            val moves: List<Pair<Int, Int>>,
        )

        /**
         * Resolves consecutive neighbour swaps for a finger-dragged item across variable-height cards,
         * adjusting [dragOffsetY] by each crossed neighbour's `(height + gap)` so `layoutTop + offsetY`
         * stays continuous under the finger without oscillation.
         */
        fun resolveDragSteps(
            ids: List<Long>,
            draggedId: Long,
            dragOffsetY: Float,
            heightsPx: Map<Long, Int>,
            gapPx: Float,
            hysteresisPx: Float,
        ): DragStepResult {
            var idx = ids.indexOf(draggedId)
            if (idx < 0) return DragStepResult(dragOffsetY, emptyList())
            val working = ids.toMutableList()
            var offset = dragOffsetY
            val moves = ArrayList<Pair<Int, Int>>(2)

            while (idx < working.lastIndex) {
                val nextH = heightsPx[working[idx + 1]]?.takeIf { it > 0 } ?: break
                val step = nextH + gapPx
                if (offset > step * 0.5f + hysteresisPx) {
                    moves.add(idx to (idx + 1))
                    working.add(idx + 1, working.removeAt(idx))
                    offset -= step
                    idx++
                } else {
                    break
                }
            }
            while (idx > 0) {
                val prevH = heightsPx[working[idx - 1]]?.takeIf { it > 0 } ?: break
                val step = prevH + gapPx
                if (offset < -(step * 0.5f + hysteresisPx)) {
                    moves.add(idx to (idx - 1))
                    working.add(idx - 1, working.removeAt(idx))
                    offset += step
                    idx--
                } else {
                    break
                }
            }
            return DragStepResult(offset, moves)
        }

        private fun credentialPrefsOrNull(context: Context): SharedPreferences? {
            if (!KeyboardSettings.isUserUnlocked(context)) return null
            return runCatching {
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            }.getOrNull()
        }

        fun create(context: Context): TemplateStore {
            val prefs = credentialPrefsOrNull(context)
            return TemplateStore(prefs?.let(::PrefsStorage))
        }

        fun registerListener(
            context: Context,
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ): Boolean {
            val prefs = credentialPrefsOrNull(context) ?: return false
            prefs.registerOnSharedPreferenceChangeListener(listener)
            return true
        }

        fun unregisterListener(
            context: Context,
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) {
            credentialPrefsOrNull(context)?.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
}
