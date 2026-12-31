package io.github.clearfeed

import io.github.clearfeed.filter.GeminiInteractionsClient
import io.github.clearfeed.model.AppLanguage
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FactCheckStatus
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.TokenUsage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GeminiInteractionsClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: GeminiInteractionsClient
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = GeminiInteractionsClient(baseUrl = server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun classifyBatch_sendsInteractionsContractAndParsesSteps() = runTest {
        val responseBody = """
            {
              "id": "int_001",
              "steps": [
                { "type": "thought", "content": [{ "type": "text", "text": "analyzing..." }] },
                {
                  "type": "model_output",
                  "content": [
                    {
                      "type": "text",
                      "text": "{\"results\":[{\"id\":\"p1\",\"category\":\"SOFT_AD\",\"confidence\":0.92,\"reason\":\"拉踩种草软广\"}]}"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseBody))

        val settings = AppSettings(
            geminiApiKey = "test-gemini-key",
            geminiFastModel = "gemini-3.5-flash-lite"
        )
        val post = ExtractedPost(
            postIdHash = "p1",
            platform = SocialPlatform.XIAOHONGSHU,
            screenContext = ScreenContext.POST_DETAIL,
            author = "护肤博主",
            content = "某大牌闷痘，换了这个小众精华直接起飞！",
            bounds = NodeBounds(0, 0, 1080, 1000)
        )

        val result = client.classifyBatch(listOf(post), settings)
        assertTrue(result.isSuccess)
        val verdicts = result.getOrThrow()
        assertEquals(1, verdicts.size)
        assertEquals(FilterCategory.SOFT_AD, verdicts[0].category)
        assertEquals(0.92f, verdicts[0].confidence)
        assertEquals("拉踩种草软广", verdicts[0].reason)

        val recorded = server.takeRequest()
        assertEquals("/v1beta/interactions", recorded.path)
        assertEquals("test-gemini-key", recorded.getHeader("x-goog-api-key"))
        assertEquals("2026-05-20", recorded.getHeader("Api-Revision"))

        val reqJson = json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        assertEquals("gemini-3.5-flash-lite", reqJson["model"]?.jsonPrimitive?.content)
        assertFalse(reqJson["store"]!!.jsonPrimitive.boolean)
        val genCfg = reqJson["generation_config"]!!.jsonObject
        assertNull(genCfg["temperature"])
        assertNull(genCfg["top_p"])
        assertNull(genCfg["top_k"])
        assertNull(genCfg["thinking_level"])
        assertEquals("application/json", reqJson["response_format"]!!.jsonObject["mime_type"]?.jsonPrimitive?.content)
    }

    @Test
    fun classifyBatch_usesLowThinkingLevelForNonFlashLiteModels() = runTest {
        val responseBody = """
            {
              "id": "int_003",
              "steps": [
                {
                  "type": "model_output",
                  "content": [
                    {
                      "type": "text",
                      "text": "{\"results\":[{\"id\":\"h1\",\"category\":\"NORMAL\",\"confidence\":0.95,\"reason\":\"正常讨论\"}]}"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseBody))

        val settings = AppSettings(
            geminiApiKey = "test-key",
            geminiFastModel = "gemini-helium"
        )
        val post = ExtractedPost(
            postIdHash = "h1",
            platform = SocialPlatform.X,
            screenContext = ScreenContext.SINGLE_COLUMN_FEED,
            author = "@dev",
            content = "Today I learned about Kotlin coroutines.",
            bounds = NodeBounds(0, 0, 1080, 400)
        )

        val result = client.classifyBatch(listOf(post), settings)
        assertTrue(result.isSuccess)

        val recorded = server.takeRequest()
        val reqJson = json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        val genCfg = reqJson["generation_config"]!!.jsonObject
        assertEquals("low", genCfg["thinking_level"]?.jsonPrimitive?.content)
        assertNull(genCfg["temperature"])
    }

    @Test
    fun classifyBatch_reportsTokenUsageAndUsesEnglishPromptWhenEn() = runTest {
        val responseBody = """
            {
              "id": "int_004",
              "usage": {
                "total_input_tokens": 400,
                "total_output_tokens": 80,
                "total_thought_tokens": 20
              },
              "steps": [
                {
                  "type": "model_output",
                  "content": [
                    {
                      "type": "text",
                      "text": "{\"results\":[{\"id\":\"u1\",\"category\":\"SOFT_AD\",\"confidence\":0.91,\"reason\":\"Disguised product seeding\"}]}"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseBody))

        val settings = AppSettings(
            appLanguage = AppLanguage.EN,
            geminiApiKey = "test-key",
            geminiFastModel = "gemini-3.5-flash-lite"
        )
        val post = ExtractedPost(
            postIdHash = "u1",
            platform = SocialPlatform.X,
            screenContext = ScreenContext.SINGLE_COLUMN_FEED,
            author = "@seller",
            content = "Hidden serum dupe! Link in bio.",
            bounds = NodeBounds(0, 0, 1080, 400)
        )

        var capturedUsage: TokenUsage? = null
        val result = client.classifyBatch(listOf(post), settings) { capturedUsage = it }
        assertTrue(result.isSuccess)
        assertEquals(400L, capturedUsage?.inputTokens)
        assertEquals(80L, capturedUsage?.outputTokens)
        assertEquals(20L, capturedUsage?.thoughtTokens)
        assertTrue((capturedUsage?.estimatedCostUsd ?: 0.0) > 0.0)

        val recorded = server.takeRequest()
        val reqJson = json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        val sys = reqJson["system_instruction"]!!.jsonPrimitive.content
        assertTrue(sys.contains("You are ClearFeed"))
    }

    @Test
    fun factCheckPost_enablesGoogleSearchTool() = runTest {
        val responseBody = """
            {
              "id": "int_002",
              "steps": [
                {
                  "type": "model_output",
                  "content": [
                    {
                      "type": "text",
                      "text": "{\"verdict\":\"FALSE_RUMOR\",\"summary\":\"权威机构已辟谣，该消息无依据。\",\"sources\":[\"reuters.com\",\"gov.cn\"]}"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseBody))

        val settings = AppSettings(
            geminiApiKey = "test-key",
            geminiFactCheckModel = "gemini-helium"
        )
        val post = ExtractedPost(
            postIdHash = "p2",
            platform = SocialPlatform.X,
            screenContext = ScreenContext.SINGLE_COLUMN_FEED,
            author = "@rumor",
            content = "突发震惊：下周所有银行冻结外币账户！",
            bounds = NodeBounds(0, 0, 1080, 500)
        )

        val result = client.factCheckPost(post, settings)
        assertTrue(result.isSuccess)
        val fc = result.getOrThrow()
        assertEquals(FactCheckStatus.FALSE_RUMOR, fc.verdict)
        assertEquals(listOf("reuters.com", "gov.cn"), fc.sources)

        val recorded = server.takeRequest()
        val reqJson = json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        assertEquals("gemini-helium", reqJson["model"]?.jsonPrimitive?.content)
        val genCfg = reqJson["generation_config"]!!.jsonObject
        assertEquals("low", genCfg["thinking_level"]?.jsonPrimitive?.content)
        assertEquals(2048, genCfg["max_output_tokens"]?.jsonPrimitive?.content?.toInt())
        val tools = reqJson["tools"]!!.jsonArray
        assertEquals("google_search", tools[0].jsonObject["type"]?.jsonPrimitive?.content)
    }
}
