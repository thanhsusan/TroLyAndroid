package vn.asis.assistant.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteConfigAndUpdateTest {

    @Test
    fun parseConfigJsonReadsAllFieldsSafely() {
        val raw = """
            {
              "configVersion": 4,
              "updatedAt": "2026-11-28",
              "announcement": "Bảo trì tối nay",
              "recommendedGeminiModel": "gemini-3.8-flash-lite",
              "forceRecommendedModel": true,
              "fallbackGeminiModels": ["gemini-2.5-flash-lite", "gemini-2.0-flash"],
              "extraChildPromptRules": "Luôn khen bé cố gắng.",
              "extraAdultPromptRules": "Trả lời ngắn gọn.",
              "remoteBlockedPackages": ["com.roblox.client", "com.zhiliaoapp.musically"],
              "remoteDailyLimitMinOverride": 45
            }
        """.trimIndent()

        val cfg = RemoteConfigManager.parseConfigJson(raw)
        assertEquals(4, cfg.configVersion)
        assertEquals("2026-11-28", cfg.updatedAt)
        assertEquals("Bảo trì tối nay", cfg.announcement)
        assertEquals("gemini-3.8-flash-lite", cfg.recommendedGeminiModel)
        assertTrue(cfg.forceRecommendedModel)
        assertEquals(listOf("gemini-2.5-flash-lite", "gemini-2.0-flash"), cfg.fallbackGeminiModels)
        assertEquals("Luôn khen bé cố gắng.", cfg.extraChildPromptRules)
        assertEquals("Trả lời ngắn gọn.", cfg.extraAdultPromptRules)
        assertTrue("com.roblox.client" in cfg.remoteBlockedPackages)
        assertEquals(45, cfg.remoteDailyLimitMinOverride)
    }

    @Test
    fun parseVersionJsonValidatesRequiredFields() {
        val valid = """
            {
              "versionCode": 2,
              "versionName": "1.1.0",
              "apkUrl": "https://github.com/thanhsusan/TroLyAndroid/releases/download/v1.1.0/TroLyAndroid-v1.1.0.apk",
              "releaseNotes": "Nâng cấp bảo mật và Camera Vision",
              "mandatory": false
            }
        """.trimIndent()

        val parsed = AppUpdateManager.parseVersionJson(valid)
        assertNotNull(parsed)
        assertEquals(2, parsed!!.versionCode)
        assertEquals("1.1.0", parsed.versionName)
        assertFalse(parsed.mandatory)

        val invalidMissingUrl = """{"versionCode": 3, "versionName": "1.2.0"}"""
        assertNull(AppUpdateManager.parseVersionJson(invalidMissingUrl))
    }
}
