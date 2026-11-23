package io.github.jerryskywalker.tmcomp.core

import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SubscriptionWriteTest {
    @Test
    fun editPreservesUntouchedRecordsAndExistingPaymentFields() {
        val source = Json.parseToJsonElement("""
            {"ok":true,"updatedAt":"one","subscriptions":[
            {"id":"a","planName":"Old","note":"keep","topUps":[{"date":"2026-10-01","amountMinor":22,"note":"keep"}]},
            {"id":"b","planName":"Second","binding":{"accountKey":"sample"}}]}
        """.trimIndent()).jsonObject
        val input = Json.parseToJsonElement("""{"id":"a","planName":"New","topUps":[{"date":"2026-11-23","amountMinor":100}]}""").jsonObject
        val updated = subscriptionPatch("a", input, source, "one")
        val rows = updated.getValue("subscriptions").jsonArray
        assertEquals("New", rows[0].jsonObject.getValue("planName").jsonPrimitive.content)
        assertEquals("keep", rows[0].jsonObject.getValue("note").jsonPrimitive.content)
        val receipts = rows[0].jsonObject.getValue("topUps").jsonArray
        assertEquals(2, receipts.size)
        assertEquals("keep", receipts[0].jsonObject.getValue("note").jsonPrimitive.content)
        assertEquals(source.getValue("subscriptions").jsonArray[1], rows[1])
        assertEquals("one", updated.getValue("baseUpdatedAt").jsonPrimitive.content)
        assertEquals(409, assertThrows(HubException::class.java) {
            subscriptionPatch("a", input, source, "stale")
        }.status)
    }
}
