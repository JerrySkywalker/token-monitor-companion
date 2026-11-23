package io.github.jerryskywalker.tmcomp.core

import kotlinx.serialization.json.*

fun subscriptionPatch(existingId: String?, changes: JsonObject?, source: JsonObject, base: String): JsonObject {
    require(source["ok"]?.jsonPrimitive?.booleanOrNull == true) { "无法读取 Hub 订阅" }
    val latest = source["updatedAt"]?.jsonPrimitive?.contentOrNull.orEmpty()
    if (latest != base) throw HubException(409)
    val records = source["subscriptions"] as? JsonArray ?: throw IllegalArgumentException("订阅列表无效")
    val previous = records.filterIsInstance<JsonObject>()
    require(previous.size == records.size) { "订阅列表格式不受支持" }
    val id = changes?.get("id")?.jsonPrimitive?.contentOrNull ?: existingId
    require(!id.isNullOrBlank() && (existingId == null || id == existingId)) { "订阅 ID 无效" }
    val index = previous.indexOfFirst { it["id"]?.jsonPrimitive?.contentOrNull == id }
    if ((existingId == null && index >= 0) || (existingId != null && index < 0)) throw HubException(409)
    val next = previous.toMutableList()
    if (changes == null) next.removeAt(index)
    else if (index >= 0) {
        val merged = (next[index] + changes).toMutableMap()
        val additions = changes["topUps"] as? JsonArray
        if (additions != null) {
            val receipts = (next[index]["topUps"] as? JsonArray).orEmpty()
            merged["topUps"] = JsonArray(receipts + additions)
        }
        next[index] = JsonObject(merged)
    } else next.add(changes)
    return buildJsonObject {
        put("baseUpdatedAt", base)
        put("subscriptions", JsonArray(next))
    }
}
