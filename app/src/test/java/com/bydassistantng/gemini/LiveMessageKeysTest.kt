package com.bydassistantng.gemini

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveMessageKeysTest {
    @Test
    fun messagesTheClientReadsHaveNoUnknownFields() {
        assertEquals(emptyList<String>(), LiveMessageKeys.unknown("""{"setupComplete":{}}"""))
        assertEquals(emptyList<String>(), LiveMessageKeys.unknown("""{"serverContent":{"turnComplete":true},"usageMetadata":{"totalTokenCount":12}}"""))
        assertEquals(emptyList<String>(), LiveMessageKeys.unknown("""{"sessionResumptionUpdate":{"newHandle":"h","resumable":true}}"""))
    }

    @Test
    fun aFieldTheClientDoesNotReadIsNamed() {
        assertEquals(listOf("error"), LiveMessageKeys.unknown("""{"error":{"code":429,"message":"quota"}}"""))
        assertEquals(listOf("somethingNew"), LiveMessageKeys.unknown("""{"serverContent":{},"somethingNew":1}"""))
    }

    @Test
    fun whatIsNotAJsonObjectIsNotReportedAsUnknown() {
        assertEquals(emptyList<String>(), LiveMessageKeys.unknown("not json"))
        assertEquals(emptyList<String>(), LiveMessageKeys.unknown("[1,2]"))
        assertEquals(emptyList<String>(), LiveMessageKeys.unknown(""))
    }
}
