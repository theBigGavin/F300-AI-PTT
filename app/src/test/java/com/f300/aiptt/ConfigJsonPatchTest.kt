package com.f300.aiptt

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigJsonPatchTest {
    @Test
    fun fillerTogglePreservesOperatorFieldsAndNestedKeys() {
        val original = """{"testMode":true,"kioskExitPinHash":"pbkdf2-sha1${'$'}30000${'$'}aa${'$'}bb","baseUrl":"https://example.invalid/v1","keys":{"ptt":139,"confirm":140}}"""
        val patched = ConfigJsonPatch.withFillerEnabled(original, false)
        assertNotNull(patched)
        val root = JSONObject(patched!!)
        assertEquals(false, root.getBoolean("fillerEnabled"))
        assertEquals(true, root.getBoolean("testMode"))
        assertEquals("pbkdf2-sha1${'$'}30000${'$'}aa${'$'}bb", root.getString("kioskExitPinHash"))
        assertEquals("https://example.invalid/v1", root.getString("baseUrl"))
        assertEquals(139, root.getJSONObject("keys").getInt("ptt"))
        assertEquals(140, root.getJSONObject("keys").getInt("confirm"))
        assertFalse(patched.contains("\"kioskExitPin\""))
    }

    @Test
    fun togglingBackRestoresTheFlagWithoutLosingOtherFields() {
        val first = ConfigJsonPatch.withFillerEnabled("""{"testMode":true}""", false)!!
        val second = ConfigJsonPatch.withFillerEnabled(first, true)!!
        val root = JSONObject(second)
        assertTrue(root.getBoolean("fillerEnabled"))
        assertTrue(root.getBoolean("testMode"))
        assertEquals(2, root.length())
    }

    @Test
    fun blankOrMissingConfigStartsANewObjectWithTheFlag() {
        for (raw in listOf(null, "", "   ", "\uFEFF")) {
            val patched = ConfigJsonPatch.withFillerEnabled(raw, false)
            assertNotNull("raw=$raw", patched)
            assertEquals(false, JSONObject(patched!!).getBoolean("fillerEnabled"))
        }
        val withBom = ConfigJsonPatch.withFillerEnabled("\uFEFF{\"testMode\":true}", false)!!
        assertTrue(JSONObject(withBom).getBoolean("testMode"))
    }

    @Test
    fun invalidJsonReturnsNullSoCorruptConfigIsNeverOverwritten() {
        assertNull(ConfigJsonPatch.withFillerEnabled("{not json", false))
        assertNull(ConfigJsonPatch.withFillerEnabled("[1,2,3]", false))
        assertNull(ConfigJsonPatch.withFillerEnabled("null", false))
    }
}
