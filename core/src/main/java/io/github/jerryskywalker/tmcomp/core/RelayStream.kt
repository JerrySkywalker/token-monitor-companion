package io.github.jerryskywalker.tmcomp.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.serialization.json.*

/** A complete reconnect resets this state. REST responses never replace its baseline. */
internal class RelayStream {
    private var stats: JsonObject? = null
    private var revision: Long? = null

    fun event(kind: String, frame: String): String? {
        if (kind !in setOf("", "snapshot", "stats", "delta", "freshness")) return null
        val data = try { wireJson.parseToJsonElement(frame) as? JsonObject }
        catch (_: IllegalArgumentException) { null } ?: throw IOException("Relay 实时帧无效")
        val nextRevision = (data["revision"] as? JsonPrimitive)?.longOrNull
        val next = when (kind) {
            "delta", "freshness" -> {
                val before = stats ?: throw IOException("Relay 实时流缺少快照")
                val base = (data["baseRevision"] as? JsonPrimitive)?.longOrNull
                if (revision != null || nextRevision != null || kind == "delta") {
                    if (revision == null || revision != base || nextRevision != base?.plus(1)) {
                        throw IOException("Relay 实时流修订不连续")
                    }
                }
                if (kind == "freshness") {
                    applyRelayFreshness(before, data["stats"] as? JsonObject ?: throw IOException("Relay 时间帧无效"))
                } else {
                    val patch = data["patch"] as? JsonArray ?: throw IOException("Relay 增量帧无效")
                    if (patch.size > 4_096) throw IOException("Relay 实时增量过大")
                    patch.fold< JsonElement, JsonElement >(before) { value, edit -> patchRelay(value, edit) } as? JsonObject
                        ?: throw IOException("Relay 实时快照无效")
                }
            }
            else -> data["stats"] as? JsonObject ?: throw IOException("Relay 实时快照无效")
        }
        if (next["periods"] !is JsonObject) throw IOException("Relay 实时快照缺少统计周期")
        stats = next
        revision = nextRevision
        return next.toString()
    }
}

private fun patchRelay(root: JsonElement, raw: JsonElement): JsonElement {
    val edit = raw as? JsonObject ?: throw IOException("Relay 增量操作无效")
    val path = edit["path"].string() ?: throw IOException("Relay 增量路径无效")
    val op = edit["op"].string()
    val value = edit["value"]
    if (op !in setOf("add", "remove", "replace") || (op != "remove" && value == null) ||
        path.length > 4_096 || (path.isNotEmpty() && !path.startsWith('/'))) throw IOException("Relay 增量操作无效")
    if (path.isEmpty()) return value ?: throw IOException("Relay 实时基线已移除")
    val parts = path.substring(1).split('/').map { part ->
        if (Regex("~(?![01])").containsMatchIn(part)) throw IOException("Relay 增量路径无效")
        part.replace("~1", "/").replace("~0", "~")
    }
    if (parts.size > 32) throw IOException("Relay 增量嵌套过深")
    fun update(node: JsonElement, level: Int): JsonElement {
        val key = parts[level]
        val leaf = level == parts.lastIndex
        return when (node) {
            is JsonObject -> JsonObject(node.toMutableMap().apply {
                if (!leaf) put(key, update(get(key) ?: throw IOException("Relay 增量路径不存在"), level + 1))
                else {
                    if (op != "add" && key !in this) throw IOException("Relay 增量路径不存在")
                    if (op == "remove") remove(key) else put(key, requireNotNull(value))
                }
            })
            is JsonArray -> JsonArray(node.toMutableList().apply {
                val append = leaf && op == "add"
                val index = if (key == "-" && append) size else key.takeIf { it.matches(Regex("0|[1-9][0-9]*")) }?.toIntOrNull()
                    ?: throw IOException("Relay 增量数组索引无效")
                if (index !in 0 until size && !(append && index == size)) throw IOException("Relay 增量数组越界")
                if (!leaf) set(index, update(get(index), level + 1))
                else when (op) {
                    "add" -> add(index, requireNotNull(value))
                    "remove" -> removeAt(index)
                    else -> set(index, requireNotNull(value))
                }
            })
            else -> throw IOException("Relay 增量路径不可展开")
        }
    }
    return update(root, 0)
}

private fun updateClocks(container: JsonObject, changes: JsonObject?): JsonObject {
    if (changes == null) return container
    val periods = container["periods"] as? JsonObject ?: return container
    val next = JsonObject(periods.mapValues { (name, value) ->
        val period = value as? JsonObject ?: return@mapValues value
        val clocks = changes[name] as? JsonObject ?: return@mapValues period
        val sessions = period["sessions"] as? JsonObject ?: return@mapValues period
        val updated = JsonObject(sessions.mapValues clock@{ (key, row) ->
            val session = row as? JsonObject ?: return@clock row
            val activity = session["liveActivity"] as? JsonObject ?: return@clock session
            val observed = clocks[key]?.takeIf { it.string() != null } ?: return@clock session
            JsonObject(session + ("liveActivity" to JsonObject(activity + ("observedAt" to observed))))
        })
        JsonObject(period + ("sessions" to updated))
    })
    return JsonObject(container + ("periods" to next))
}

private fun applyRelayFreshness(stats: JsonObject, updates: JsonObject): JsonObject {
    val devices = (updates["devices"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        .mapNotNull { row -> row["deviceId"].string()?.let { it to row } }.toMap()
    val output = updateClocks(stats, updates["sessionActivityObservedAt"] as? JsonObject).toMutableMap()
    for (key in listOf("updatedAt", "staleAfterMs")) updates[key]?.let { output[key] = it }
    (updates["limits"] as? JsonObject)?.get("updatedAt")?.let { clock ->
        output["limits"] = JsonObject((stats["limits"] as? JsonObject).orEmpty() + ("updatedAt" to clock))
    }
    val stored = stats["devices"] as? JsonArray
    if (stored != null) output["devices"] = JsonArray(stored.map { value ->
        val device = value as? JsonObject ?: return@map value
        val source = devices[device["deviceId"].string()] ?: return@map value
        val next = updateClocks(device, source["sessionActivityObservedAt"] as? JsonObject).toMutableMap()
        for (key in listOf("receivedAt", "updatedAt", "ageMs", "stale")) source[key]?.let { next[key] = it }
        val health = device["clientHealth"] as? JsonObject
        if (health != null) source["clientHealthObservedAt"]?.let {
            next["clientHealth"] = JsonObject(health + ("observedAt" to it))
        }
        JsonObject(next)
    })
    return JsonObject(output)
}

internal fun readRelayFrames(input: InputStream, active: () -> Boolean, onFrame: (String, String) -> Unit) {
    val line = ByteArrayOutputStream()
    val data = StringBuilder()
    var kind = ""
    val buffer = ByteArray(8192)
    while (active()) {
        val length = input.read(buffer)
        if (length < 0) return
        for (index in 0 until length) {
            val byte = buffer[index].toInt() and 255
            if (byte != 10) {
                if (line.size() >= 16 * 1024 * 1024) throw IOException("Relay 实时帧过大")
                line.write(byte)
                continue
            }
            val text = line.toString(Charsets.UTF_8.name()).trimEnd('\r')
            line.reset()
            when {
                text.isEmpty() -> {
                    if (data.isNotEmpty() && active()) onFrame(kind, data.toString())
                    data.clear()
                    kind = ""
                }
                text.startsWith("event:") -> kind = text.substring(6).trim()
                text.startsWith("data:") -> {
                    if (data.length + text.length > 16 * 1024 * 1024) throw IOException("Relay 实时帧过大")
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(text.substring(5).removePrefix(" "))
                }
            }
        }
    }
}
