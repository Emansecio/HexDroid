package io.emansec.hex.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class DeliveryMode {
    INJECTED_TO_CHAT,
    SAVED_TO_CLIPBOARD
}

data class VaultEntry(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val timestampMs: Long,
    val language: String,
    val durationSec: Float,
    val rtf: Float,
    val deliveryMode: DeliveryMode,
    val targetAppLabel: String
)

class DictationVaultRepository(context: Context) {
    private val vaultFile = File(context.filesDir, "dictation_vault.json")
    // Single-threaded IO serializer prevents concurrent .tmp write races on rapid record/delete
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private val _entries = MutableStateFlow<List<VaultEntry>>(loadFromDisk())
    val entries: StateFlow<List<VaultEntry>> = _entries.asStateFlow()

    private var lastRemoved: Pair<Int, VaultEntry>? = null

    fun record(entry: VaultEntry) {
        val sevenDaysAgo = System.currentTimeMillis() - 7L * 24L * 3600L * 1000L
        val updated = buildList {
            add(entry)
            addAll(_entries.value.filter { it.timestampMs >= sevenDaysAgo })
        }.take(200)
        _entries.value = updated
        persistAsync(updated)
    }

    fun delete(entryId: String): VaultEntry? {
        val current = _entries.value
        val idx = current.indexOfFirst { it.id == entryId }
        if (idx < 0) return null
        val item = current[idx]
        lastRemoved = idx to item
        val updated = current.toMutableList().apply { removeAt(idx) }
        _entries.value = updated
        persistAsync(updated)
        return item
    }

    fun undoLastDelete() {
        val pair = lastRemoved ?: return
        lastRemoved = null
        val current = _entries.value.toMutableList()
        val insertIdx = pair.first.coerceIn(0, current.size)
        current.add(insertIdx, pair.second)
        _entries.value = current
        persistAsync(current)
    }

    fun clearAll() {
        _entries.value = emptyList()
        persistAsync(emptyList())
    }

    private fun persistAsync(list: List<VaultEntry>) {
        ioScope.launch {
            runCatching {
                val arr = JSONArray()
                for (item in list) {
                    arr.put(
                        JSONObject().apply {
                            put("id", item.id)
                            put("text", item.text)
                            put("timestampMs", item.timestampMs)
                            put("language", item.language)
                            put("durationSec", item.durationSec.toDouble())
                            put("rtf", item.rtf.toDouble())
                            put("deliveryMode", item.deliveryMode.name)
                            put("targetAppLabel", item.targetAppLabel)
                        }
                    )
                }
                val tmp = File(vaultFile.parentFile, "dictation_vault.json.tmp")
                tmp.writeText(arr.toString())
                if (vaultFile.exists()) vaultFile.delete()
                tmp.renameTo(vaultFile)
            }
        }
    }

    private fun loadFromDisk(): List<VaultEntry> {
        if (!vaultFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(vaultFile.readText())
            val out = ArrayList<VaultEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val mode = runCatching {
                    DeliveryMode.valueOf(o.optString("deliveryMode", DeliveryMode.SAVED_TO_CLIPBOARD.name))
                }.getOrDefault(DeliveryMode.SAVED_TO_CLIPBOARD)
                out.add(
                    VaultEntry(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        text = o.optString("text", ""),
                        timestampMs = o.optLong("timestampMs", System.currentTimeMillis()),
                        language = o.optString("language", "PT"),
                        durationSec = o.optDouble("durationSec", 1.0).toFloat(),
                        rtf = o.optDouble("rtf", 0.03).toFloat(),
                        deliveryMode = mode,
                        targetAppLabel = o.optString("targetAppLabel", "Geral")
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }
}
