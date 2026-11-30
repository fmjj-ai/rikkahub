package me.rerere.ai.provider.providers.openai

import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test

class ResponseSessionRequestTest {
    private val provider = ProviderSetting.OpenAI(baseUrl = "https://relay.invalid/v1", apiKey = "test")
    private val params = TextGenerationParams(model = Model(modelId = "test"))

    private fun assertSession(params: TextGenerationParams, header: String?, key: String?) = runBlocking {
        val recorded = mutableListOf<Request>()
        val api = ResponseAPI(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            recorded.add(request)
            val body = if (request.header("Accept") == "text/event-stream") {
                "data: [DONE]\n\n".toResponseBody("text/event-stream".toMediaType())
            } else {
                """{"output":[]}""".toResponseBody("application/json".toMediaType())
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }.build())
        withTimeout(5_000) {
            api.generateText(provider, listOf(UIMessage.user("first")), params)
            api.streamText(provider, listOf(UIMessage.user("different history")), params).collect()
        }
        assertEquals(2, recorded.size)
        recorded.forEachIndexed { index, request ->
            val body = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
            assertEquals("/v1/responses", request.url.encodedPath)
            assertEquals((index == 1).toString(), body.getValue("stream").jsonPrimitive.content)
            assertEquals(listOfNotNull(header), request.headers.values("X-Session-ID"))
            assertEquals(key, body["prompt_cache_key"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun `both transports send the same session in header and body`() {
        assertSession(params.copy(sessionId = "conversation-a"), "conversation-a", "conversation-a")
    }

    @Test
    fun `requests outside a conversation omit both fields`() {
        assertSession(params, null, null)
    }

    @Test
    fun `explicit custom values keep precedence without a duplicate header`() {
        assertSession(params.copy(
            sessionId = "conversation-a",
            customHeaders = listOf(CustomHeader("x-session-id", "custom-header")),
            customBody = listOf(CustomBody("prompt_cache_key", JsonPrimitive("custom-key"))),
        ), "custom-header", "custom-key")
    }
}
