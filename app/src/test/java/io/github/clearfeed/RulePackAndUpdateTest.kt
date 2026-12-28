package io.github.clearfeed

import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.BlockedAuthor
import io.github.clearfeed.model.RulePack
import io.github.clearfeed.model.RulePackAuthor
import io.github.clearfeed.model.RulePackCodec
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.update.GitHubUpdateChecker
import io.github.clearfeed.update.VersionComparator
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RulePackAndUpdateTest {

    @Test
    fun rulePack_exportNeverLeaksApiKeysAndRoundTripsCleanly() {
        val secretSettings = AppSettings(
            geminiApiKey = "AIzaSECRET_GEMINI_KEY_123",
            openAiApiKey = "sk-SECRET_OPENAI_KEY_456",
            openAiBaseUrl = "https://private.example.com/v1",
            customBlockedKeywords = "返佣, airdrop, 平替",
            customPromptInstructions = "Block disguised SaaS promos"
        )
        val authors = listOf(
            BlockedAuthor("X|@spammer", SocialPlatform.X, "@spammer", adHits = 4, isBlocked = true, updatedAtMs = 1L),
            BlockedAuthor("X|@watching", SocialPlatform.X, "@watching", adHits = 1, isBlocked = false, updatedAtMs = 2L)
        )

        val json = RulePackCodec.exportToJson("My Pack", secretSettings, authors)
        assertFalse(json.contains("AIzaSECRET_GEMINI_KEY_123"))
        assertFalse(json.contains("sk-SECRET_OPENAI_KEY_456"))
        assertFalse(json.contains("private.example.com"))
        assertFalse(json.contains("@watching"))
        assertTrue(json.contains("@spammer"))

        val parsed = RulePackCodec.parseFromJson(json).getOrThrow()
        assertEquals("My Pack", parsed.name)
        assertEquals(listOf("返佣", "airdrop", "平替"), parsed.keywords)
        assertEquals("Block disguised SaaS promos", parsed.customPrompt)
        assertEquals(listOf(RulePackAuthor("X", "@spammer")), parsed.blockedAuthors)
    }

    @Test
    fun rulePack_mergeAndReplaceModesAndBuiltInPresets() {
        val current = AppSettings(
            customBlockedKeywords = "返佣, AirDrop",
            customPromptInstructions = "Line 1"
        )

        val parsed = RulePackCodec.parseFromJson(
            """{"name":"Test Pack","keywords":["airdrop","平替","x","  flat  "],"customPrompt":"Line 2","blockedAuthors":[{"platform":"REDDIT","author":"u/spam_bot"},{"platform":"ZHIHU","author":"知乎用户"},{"platform":"INVALID","author":"@nobody"}]}"""
        ).getOrThrow()
        assertEquals(listOf("airdrop", "平替", "flat"), parsed.keywords)
        assertEquals(listOf(RulePackAuthor("REDDIT", "u/spam_bot")), parsed.blockedAuthors)

        val merged = RulePackCodec.mergeIntoSettings(current, parsed, replace = false)
        assertEquals(listOf("返佣", "AirDrop", "平替", "flat"), merged.parsedBlockedKeywords())
        assertEquals("Line 1\nLine 2", merged.customPromptInstructions)

        val replaced = RulePackCodec.mergeIntoSettings(current, parsed, replace = true)
        assertEquals(listOf("airdrop", "平替", "flat"), replaced.parsedBlockedKeywords())
        assertEquals("Line 2", replaced.customPromptInstructions)

        val zhPresets = RulePackCodec.builtInPresets(isZh = true)
        val enPresets = RulePackCodec.builtInPresets(isZh = false)
        assertEquals(3, zhPresets.size)
        assertEquals(3, enPresets.size)
        assertTrue(zhPresets.all { it.keywords.isNotEmpty() && it.customPrompt.isNotBlank() })
        assertTrue(enPresets.all { it.keywords.isNotEmpty() && it.customPrompt.isNotBlank() })
        assertTrue(RulePackCodec.parseFromJson("{}").isFailure)
    }

    @Test
    fun versionComparator_comparesSemVerProperly() {
        assertTrue(VersionComparator.isNewer("v0.4.0", "0.3.0"))
        assertTrue(VersionComparator.isNewer("v1.0.0", "0.9.9"))
        assertTrue(VersionComparator.isNewer("0.4.1", "v0.4.0"))
        assertFalse(VersionComparator.isNewer("v0.4.0", "0.4.0"))
        assertFalse(VersionComparator.isNewer("v0.3.9", "0.4.0"))
        assertFalse(VersionComparator.isNewer("v0.4.0-beta1", "0.4.0"))
    }

    @Test
    fun updateChecker_prefersReleaseApkAndHandlesUpToDateAndErrors() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val checker = GitHubUpdateChecker(latestReleaseUrl = server.url("/releases/latest").toString())

            // Newer release with both debug and release APKs -> picks release APK
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "tag_name": "v0.5.0",
                      "html_url": "https://github.com/jerryxyj/clearfeed/releases/tag/v0.5.0",
                      "published_at": "2026-12-29T00:00:00Z",
                      "body": "Release notes here",
                      "assets": [
                        {"name": "ClearFeed-v0.5.0-debug.apk", "browser_download_url": "https://example.com/debug.apk"},
                        {"name": "ClearFeed-v0.5.0.apk", "browser_download_url": "https://example.com/release.apk"}
                      ]
                    }
                    """.trimIndent()
                )
            )
            val info = checker.checkForUpdate("0.4.0").getOrThrow()
            assertNotNull(info)
            assertEquals("v0.5.0", info?.tagName)
            assertEquals("https://example.com/release.apk", info?.apkDownloadUrl)

            // Same version -> returns null
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"tag_name": "v0.4.0", "html_url": "https://example.com", "assets": []}"""
                )
            )
            assertNull(checker.checkForUpdate("0.4.0").getOrThrow())

            // Server error -> Result.failure
            server.enqueue(MockResponse().setResponseCode(500).setBody("Internal error"))
            assertTrue(checker.checkForUpdate("0.4.0").isFailure)
        } finally {
            server.shutdown()
        }
    }
}
