package io.github.clearfeed

import io.github.clearfeed.filter.OpenAiCompatibleClient
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.LlmProvider
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.TokenUsage
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenAiCompatibleClientTest {
    private lateinit var server: MockWebServer
    private val client = OpenAiCompatibleClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun classifyBatch_callsChatCompletionsAndParsesResponse() = runTest {
        val responseBody = """
            {
              "usage": {
                "prompt_tokens": 300,
                "completion_tokens": 50
              },
              "choices": [
                {
                  "message": {
                    "content": "```json\n{\"results\":[{\"id\":\"o1\",\"category\":\"SUSPECTED_MISINFO\",\"confidence\":0.88,\"reason\":\"无来源恐慌断言\"}]}\n```"
                  }
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseBody))

        val settings = AppSettings(
            llmProvider = LlmProvider.OPENAI_COMPATIBLE,
            openAiBaseUrl = server.url("/v1").toString(),
            openAiApiKey = "sk-test",
            openAiModel = "deepseek-chat"
        )
        val post = ExtractedPost(
            postIdHash = "o1",
            platform = SocialPlatform.X,
            screenContext = ScreenContext.SINGLE_COLUMN_FEED,
            author = "@anon",
            content = "据神秘消息人士透露明天将全面停电一周！",
            bounds = NodeBounds(0, 0, 1080, 400)
        )

        var capturedUsage: TokenUsage? = null
        val res = client.classifyBatch(listOf(post), settings) { capturedUsage = it }
        assertTrue(res.isSuccess)
        assertEquals(300L, capturedUsage?.inputTokens)
        assertEquals(50L, capturedUsage?.outputTokens)
        assertTrue((capturedUsage?.estimatedCostUsd ?: 0.0) > 0.0)
        val list = res.getOrThrow()
        assertEquals(1, list.size)
        assertEquals(FilterCategory.SUSPECTED_MISINFO, list[0].category)
        assertEquals("无来源恐慌断言", list[0].reason)

        val req = server.takeRequest()
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("Bearer sk-test", req.getHeader("Authorization"))
    }
}
