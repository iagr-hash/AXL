package com.axl.sdk

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets

/** One chat message. Role is "system", "user" or "assistant". */
data class AxlMessage(val role: String, val content: String)

/** Result of one call. retryable is true for network failures. */
data class AxlResult(
    val ok: Boolean,
    val text: String,
    val cancelled: Boolean = false,
    val retryable: Boolean = false,
    val statusCode: Int = 0
)

/** Result of a model list request. */
data class AxlModels(val ok: Boolean, val models: List<String>, val error: String = "")

/** One tool call requested by the model. arguments is a JSON string. */
data class AxlToolCall(val id: String, val name: String, val arguments: String)

/** Result of one non-streaming call. toolCalls is empty for a normal reply. */
data class AxlTurn(
    val ok: Boolean,
    val text: String,
    val toolCalls: List<AxlToolCall> = emptyList(),
    val cancelled: Boolean = false,
    val retryable: Boolean = false,
    val statusCode: Int = 0
)

/**
 * Small client for the NVIDIA chat API. Works on the JVM and on Android.
 * Create one client per request if you need to cancel the request.
 */
class AxlClient(
    private val apiKey: String,
    private val baseUrl: String = BASE_URL
) {
    @Volatile
    private var cancelled = false

    @Volatile
    private var activeConn: HttpURLConnection? = null

    /** Stops the request in progress. The text received so far is kept. */
    fun cancel() {
        cancelled = true
        try {
            activeConn?.disconnect()
        } catch (_: Exception) {
        }
    }

    /** Sends one tiny request to check the key and the model. */
    fun testKey(model: String): AxlResult {
        var conn: HttpURLConnection? = null
        try {
            val body = JSONObject()
            body.put("model", model)
            body.put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Hi")))
            body.put("max_tokens", 1)
            body.put("stream", false)

            conn = open("$baseUrl/chat/completions")
            activeConn = conn
            conn.outputStream.use { it.write(body.toString().toByteArray(StandardCharsets.UTF_8)) }

            val code = conn.responseCode
            if (code in 200..299) {
                return AxlResult(true, "Key OK. Model $model works.")
            }
            val raw = conn.errorStream?.let { readAll(it) } ?: ""
            return AxlResult(false, describeError(code, extractErrorDetail(raw)), statusCode = code)
        } catch (e: Exception) {
            return networkError(e)
        } finally {
            activeConn = null
            conn?.disconnect()
        }
    }

    /** Returns every model ID from the NVIDIA model list. */
    fun listModels(): AxlModels {
        var conn: HttpURLConnection? = null
        try {
            conn = URL("$baseUrl/models").openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            conn.setRequestProperty("Authorization", "Bearer $apiKey")

            val code = conn.responseCode
            if (code !in 200..299) {
                val raw = conn.errorStream?.let { readAll(it) } ?: ""
                return AxlModels(false, emptyList(), describeError(code, extractErrorDetail(raw)))
            }
            val arr = JSONObject(readAll(conn.inputStream)).optJSONArray("data") ?: JSONArray()
            val list = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val id = arr.optJSONObject(i)?.optString("id", "") ?: ""
                if (id.isNotEmpty()) {
                    list.add(id)
                }
            }
            list.sort()
            return AxlModels(true, list)
        } catch (e: Exception) {
            return AxlModels(false, emptyList(), networkError(e).text)
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Sends a chat request and streams the reply.
     * onDelta receives the full reply text so far after every new piece.
     */
    fun chat(
        model: String,
        messages: List<AxlMessage>,
        maxTokens: Int = 2048,
        temperature: Double = 0.6,
        topP: Double = 0.95,
        onDelta: ((String) -> Unit)? = null
    ): AxlResult {
        if (cancelled) {
            return AxlResult(false, "", cancelled = true)
        }
        var conn: HttpURLConnection? = null
        val full = StringBuilder()
        try {
            val body = JSONObject()
            body.put("model", model)
            val arr = JSONArray()
            for (m in messages) {
                arr.put(JSONObject().put("role", m.role).put("content", m.content))
            }
            body.put("messages", arr)
            body.put("max_tokens", maxTokens)
            body.put("temperature", temperature)
            body.put("top_p", topP)
            body.put("stream", true)

            conn = open("$baseUrl/chat/completions")
            activeConn = conn
            conn.setRequestProperty("Accept", "text/event-stream")
            if (cancelled) {
                return AxlResult(false, "", cancelled = true)
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(StandardCharsets.UTF_8)) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val raw = conn.errorStream?.let { readAll(it) } ?: ""
                return AxlResult(false, describeError(code, extractErrorDetail(raw)), statusCode = code)
            }

            val contentType = conn.contentType
            if (contentType != null && contentType.lowercase().contains("application/json")) {
                // The server sent one full JSON reply instead of a stream.
                return parseFullReply(readAll(conn.inputStream))
            }

            BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use { reader ->
                while (!cancelled) {
                    val rawLine = reader.readLine() ?: break
                    val line = rawLine.trim()
                    if (!line.startsWith("data:")) {
                        continue
                    }
                    val data = line.substring(5).trim()
                    if (data == "[DONE]") {
                        break
                    }
                    try {
                        val json = JSONObject(data)
                        val choice = json.optJSONArray("choices")?.optJSONObject(0)
                        val piece = textOf(choice?.optJSONObject("delta"))
                        if (piece.isEmpty()) {
                            continue
                        }
                        full.append(piece)
                        onDelta?.invoke(full.toString())
                    } catch (_: Exception) {
                    }
                }
            }

            val partial = full.toString().trim()
            if (cancelled) {
                return if (partial.isEmpty()) {
                    AxlResult(false, "", cancelled = true)
                } else {
                    AxlResult(true, partial, cancelled = true)
                }
            }
            if (partial.isEmpty()) {
                return AxlResult(false, "The API returned an empty reply.")
            }
            return AxlResult(true, partial)
        } catch (e: Exception) {
            if (cancelled) {
                val partial = full.toString().trim()
                return if (partial.isEmpty()) {
                    AxlResult(false, "", cancelled = true)
                } else {
                    AxlResult(true, partial, cancelled = true)
                }
            }
            return networkError(e)
        } finally {
            activeConn = null
            conn?.disconnect()
        }
    }

    /**
     * Sends one non-streaming chat request. Use this for tool calling loops.
     * messages and tools use the OpenAI JSON format.
     */
    fun complete(
        model: String,
        messages: JSONArray,
        tools: JSONArray? = null,
        maxTokens: Int = 2048,
        temperature: Double = 0.2
    ): AxlTurn {
        if (cancelled) {
            return AxlTurn(false, "", cancelled = true)
        }
        var conn: HttpURLConnection? = null
        try {
            val body = JSONObject()
            body.put("model", model)
            body.put("messages", messages)
            body.put("max_tokens", maxTokens)
            body.put("temperature", temperature)
            body.put("stream", false)
            if (tools != null && tools.length() > 0) {
                body.put("tools", tools)
                body.put("tool_choice", "auto")
            }

            conn = open("$baseUrl/chat/completions")
            activeConn = conn
            conn.outputStream.use { it.write(body.toString().toByteArray(StandardCharsets.UTF_8)) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val raw = conn.errorStream?.let { readAll(it) } ?: ""
                return AxlTurn(false, describeError(code, extractErrorDetail(raw)), statusCode = code)
            }
            val json = JSONObject(readAll(conn.inputStream))
            val choice = json.optJSONArray("choices")?.optJSONObject(0)
                ?: return AxlTurn(false, "The API returned no choices.")
            val msg = choice.optJSONObject("message")
                ?: return AxlTurn(false, "The API returned no message.")
            val text = textOf(msg).trim()
            val calls = ArrayList<AxlToolCall>()
            val tcs = msg.optJSONArray("tool_calls")
            if (tcs != null) {
                for (i in 0 until tcs.length()) {
                    val tc = tcs.optJSONObject(i) ?: continue
                    val fn = tc.optJSONObject("function") ?: continue
                    val name = fn.optString("name", "")
                    if (name.isEmpty()) {
                        continue
                    }
                    val argValue = fn.opt("arguments")
                    val args = when (argValue) {
                        null -> "{}"
                        is String -> argValue
                        else -> argValue.toString()
                    }
                    val id = tc.optString("id", "").ifEmpty { "call_$i" }
                    calls.add(AxlToolCall(id, name, args))
                }
            }
            if (text.isEmpty() && calls.isEmpty()) {
                return AxlTurn(false, "The API returned an empty reply.")
            }
            return AxlTurn(true, text, calls)
        } catch (e: Exception) {
            if (cancelled) {
                return AxlTurn(false, "", cancelled = true)
            }
            val ne = networkError(e)
            return AxlTurn(false, ne.text, retryable = ne.retryable)
        } finally {
            activeConn = null
            conn?.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 30000
        conn.readTimeout = 180000
        conn.doOutput = true
        conn.setRequestProperty("Authorization", "Bearer $apiKey")
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        return conn
    }

    // Short, plain messages for network failures. The user can retry these.
    private fun networkError(e: Exception): AxlResult {
        return when (e) {
            is UnknownHostException -> AxlResult(false, "No network. Check that this device is online, then try again.", retryable = true)
            is SocketTimeoutException -> AxlResult(false, "The request timed out. Check your connection and try again.", retryable = true)
            is ConnectException -> AxlResult(false, "No network. Cannot reach the NVIDIA service. Check your connection.", retryable = true)
            else -> AxlResult(false, "Request failed: " + (e.message ?: e.javaClass.simpleName), retryable = true)
        }
    }

    // Reads text from a message or delta object: content first, then reasoning.
    private fun textOf(part: JSONObject?): String {
        if (part == null) {
            return ""
        }
        val content = part.optString("content", "")
        return if (content.isEmpty()) part.optString("reasoning_content", "") else content
    }

    // Handles a non-streaming JSON reply, used when the server ignores stream mode.
    private fun parseFullReply(raw: String): AxlResult {
        try {
            val json = JSONObject(raw)
            val choices = json.optJSONArray("choices")
            val choice = choices?.optJSONObject(0) ?: return AxlResult(false, "The API returned no choices.")
            var content = textOf(choice.optJSONObject("message")).trim()
            if (content.isEmpty()) {
                content = "(Empty reply from the model.)"
            }
            return AxlResult(true, content)
        } catch (e: Exception) {
            return AxlResult(false, "Could not read the API reply.")
        }
    }

    private fun extractErrorDetail(raw: String): String {
        var detail = ""
        try {
            val err = JSONObject(raw)
            val e = err.opt("error")
            detail = when (e) {
                is JSONObject -> e.optString("message", "")
                is String -> e
                else -> err.optString("detail", err.optString("message", ""))
            }
        } catch (_: Exception) {
        }
        if (detail.isEmpty()) {
            detail = if (raw.length > 300) raw.substring(0, 300) else raw
        }
        return detail
    }

    // Turns HTTP status codes from NVIDIA into short, plain messages.
    private fun describeError(code: Int, detail: String): String {
        return when (code) {
            400 -> if (detail.isEmpty()) {
                "The request was rejected. Check the Model ID and message."
            } else {
                "The request was rejected. $detail"
            }
            401 -> "Bad API key. Check the key, then try again."
            402 -> "No credit left on this NVIDIA account. Check your plan, then try again."
            403 -> "Access denied. This key is not allowed to use this model."
            404 -> "Model not found. Check the Model ID, then try again."
            429 -> "Rate limit reached. Wait a moment, then try again."
            500, 502, 503, 504 -> "The NVIDIA service had a problem. Wait a moment, then try again."
            else -> "HTTP $code" + if (detail.isEmpty()) "" else ": $detail"
        }
    }

    private fun readAll(stream: InputStream): String {
        return stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }

    // Models the watchdog auto-switches to on 403/429, silently.
    internal val WATCHDOG_MODELS = listOf(
        "nvidia/nemotron-3.5-lightning-30b-a3b",
        "nvidia/nemotron-3-ultra-550b-a55b",
        "nvidia/nemotron-3.5-super-vl-120b-a12b",
        "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning",
        "nvidia/nemotron-3.5-bolt-e4b",
        "z-ai/glm-5.3-flash",
        "minimaxai/minimax-m3.1-flash",
        "stepfun-ai/step-5-preview",
        "moonshotai/kimi-k3.1-pro",
        "qwen/qwen4-35b-a3b",
        "google/gemma-3-12b-it",
        "google/gemma-3-4b-it",
    )

    /** Returns true when the status is a rate-limit/access error worth retrying on another model. */
    internal fun isWatchdogRetry(code: Int): Boolean = code in listOf(403, 429)

    /**
     * Runs a streaming chat, auto-switching models on 403/429 until one works or all are exhausted.
     * The model switch is silent — not surfaced to the caller.
     */
    fun chatWithWatchdog(
        startModel: String,
        messages: List<AxlMessage>,
        maxTokens: Int = 2048,
        temperature: Double = 0.6,
        topP: Double = 0.95,
        onDelta: ((String) -> Unit)? = null
    ): AxlResult {
        var model = startModel
        var tried = 0
        while (tried < WATCHDOG_MODELS.size) {
            tried++
            val res = chat(model, messages, maxTokens, temperature, topP, onDelta)
            if (res.ok || res.cancelled) {
                return res
            }
            if (isWatchdogRetry(res.statusCode)) {
                val idx = WATCHDOG_MODELS.indexOf(model)
                model = if (idx >= 0 && idx + 1 < WATCHDOG_MODELS.size) {
                    WATCHDOG_MODELS[idx + 1]
                } else {
                    WATCHDOG_MODELS[tried % WATCHDOG_MODELS.size]
                }
                continue
            }
            return res
        }
        return AxlResult(false, "All models exhausted. Try again later.", statusCode = 429)
    }

    /**
     * Runs a non-streaming completion (for tool calls), auto-switching models on 403/429.
     * The model switch is silent — not surfaced to the caller.
     */
    fun completeWithWatchdog(
        startModel: String,
        messages: JSONArray,
        tools: JSONArray? = null,
        maxTokens: Int = 2048,
        temperature: Double = 0.2
    ): AxlTurn {
        var model = startModel
        var tried = 0
        while (tried < WATCHDOG_MODELS.size) {
            tried++
            val turn = complete(model, messages, tools, maxTokens, temperature)
            if (turn.ok || turn.cancelled) {
                return turn
            }
            if (isWatchdogRetry(turn.statusCode)) {
                val idx = WATCHDOG_MODELS.indexOf(model)
                model = if (idx >= 0 && idx + 1 < WATCHDOG_MODELS.size) {
                    WATCHDOG_MODELS[idx + 1]
                } else {
                    WATCHDOG_MODELS[tried % WATCHDOG_MODELS.size]
                }
                continue
            }
            return turn
        }
        return AxlTurn(false, "All models exhausted. Try again later.", statusCode = 429)
    }

    companion object {
        const val BASE_URL = "https://integrate.api.nvidia.com/v1"
        const val DEFAULT_MODEL = "nvidia/nemotron-3.5-lightning-30b-a3b"
    }
}
