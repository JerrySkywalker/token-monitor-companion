package io.github.jerryskywalker.tmcomp.core

import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

@Serializable
data class RelayModelPresentation(
    val aliasRevision: Int? = null,
    val aliases: Map<String, String> = emptyMap(),
    val grouping: String? = null,
    val pricingRevision: Int? = null,
    val prices: Map<String, Map<String, Double>> = emptyMap(),
) {
    fun modelResolver(modelIds: List<String>): (String) -> String {
        val explicit = aliases.mapKeys { modelKey(it.key) }
        val inferred = when (grouping) {
            "duplicates", "prefix" -> modelIds.distinct().groupBy { modelKey(modelLeaf(it)) }.values
                .filter { grouping == "prefix" || it.size > 1 }.flatMap { group ->
                    val canonical = modelLeaf(group.sortedWith(compareBy<String> { it != modelLeaf(it) }
                        .thenBy { modelLeaf(it) != modelLeaf(it).lowercase(Locale.ROOT) }
                        .thenBy { modelSeparator.containsMatchIn(modelLeaf(it)) }.thenBy { modelLeaf(it).length }
                        .thenBy { it.lowercase(Locale.ROOT) }.thenBy { it }).first())
                    group.map { modelKey(it) to canonical }
                }.toMap()
            else -> emptyMap()
        }
        return { model ->
            explicit[modelKey(model)] ?: inferred[modelKey(model)]?.let { explicit[modelKey(it)] ?: it } ?: model
        }
    }
}

private val modelSeparator = Regex("[._\\s]+")
private val modelDashes = Regex("-+")
private fun modelKey(value: String) = value.trim().lowercase(Locale.ROOT)
    .replace(modelSeparator, "-").replace(modelDashes, "-").trim('-')
private fun modelLeaf(value: String) = value.split('/').lastOrNull { it.isNotBlank() } ?: value

internal suspend fun Hub.sharedModelPresentation(revisions: JsonObject?, previous: RelayModelPresentation?): RelayModelPresentation? {
    val previousValue = previous ?: RelayModelPresentation()
    var value = previousValue
    val aliasRevision = revisions?.get("modelAliases").count()?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
    if (aliasRevision != null && aliasRevision != value.aliasRevision) {
        val setting = readOptionalSetting(RelaySetting.MODEL_ALIASES, aliasRevision)
        if (setting != null) {
            val data = setting.value as? JsonObject
            val aliases = (data?.get("modelAliases") as? JsonObject).orEmpty().mapNotNull { (source, target) ->
                target.string()?.takeIf { source.length in 1..256 && it.length in 1..256 }?.let { source to it }
            }.toMap()
            value = value.copy(aliasRevision = setting.revision, aliases = aliases, grouping = data?.get("modelAliasGrouping").string())
        }
    }
    val pricingRevision = revisions?.get("customPricing").count()?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
    if (pricingRevision != null && pricingRevision != value.pricingRevision) {
        val setting = readOptionalSetting(RelaySetting.CUSTOM_PRICING, pricingRevision)
        if (setting != null) {
            val prices = (setting.value as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { row ->
                val model = row["modelId"].string()?.takeIf { it.length in 1..256 } ?: return@mapNotNull null
                val rates = listOf("inputPerM", "outputPerM", "cacheReadPerM", "cacheWritePerM", "cacheWrite1hPerM")
                    .mapNotNull { field -> row[field].number()?.takeIf { it >= 0.0 }?.let { field to it } }.toMap()
                model to rates
            }.toMap()
            value = value.copy(pricingRevision = setting.revision, prices = prices)
        }
    }
    return value.takeIf { it.aliasRevision != null || it.pricingRevision != null }
}

private suspend fun Hub.readOptionalSetting(kind: RelaySetting, revision: Int): RelaySharedSetting? {
    if (revision == 0) return RelaySharedSetting()
    return try {
        relaySetting(kind).takeIf { it.revision >= revision }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
