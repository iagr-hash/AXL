package com.example.nvidiachat

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/** One MCP server saved on the phone. */
data class McpServer(val name: String, val url: String)

/** One MCP tool, exposed to the model with a safe function name. */
data class McpToolDef(
    val exposedName: String,
    val server: McpServer,
    val toolName: String,
    val description: String,
    val inputSchema: JSONObject
)

// Small MCP client over streamable HTTP. It does the initialize handshake,
// then sends tools/list or tools/call as JSON-RPC 2.0.
object Mcp {

    fun parseServers(raw: String?): MutableList<McpServer> {
        val list = ArrayList<McpServer>()
        if (raw.isNullOrEmpty()) {
            return list
        }
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url", "").trim()
                if (url.isEmpty()) {
                    continue
                }
                val name = o.optString("name", "").trim().ifEmpty { hostOf(url) }
                list.add(McpServer(name, url))
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun serversJson(list: List<McpServer>): String {
        val arr = JSONArray()
        for (s in list) {
            arr.put(JSONObject().put("name", s.name).put("url", s.url))
        }
        return arr.toString()
    }

    fun hostOf(url: String): String {
        return try {
            URL(url).host ?: url
        } catch (_: Exception) {
            url
        }
    }

    // Lists the tools of every server. Bad servers go into errors and are skipped.
    fun fetchTools(servers: List<McpServer>): Pair<List<McpToolDef>, List<String>> {
        val tools = ArrayList<McpToolDef>()
        val errors = ArrayList<String>()
        for ((index, server) in servers.withIndex()) {
            try {
                val session = McpSession(server.url)
                session.initialize()
                val rawTools = session.listTools()
                for (i in 0 until rawTools.length()) {
                    val t = rawTools.optJSONObject(i) ?: continue
                    val name = t.optString("name", "").trim()
                    if (name.isEmpty()) {
                        continue
                    }
                    val schema = t.optJSONObject("inputSchema")
                        ?: JSONObject().put("type", "object").put("properties", JSONObject())
                    tools.add(
                        McpToolDef(
                            exposedName = exposedName(index, name),
                            server = server,
                            toolName = name,
                            description = t.optString("description", "").trim(),
                            inputSchema = schema
                        )
                    )
                }
            } catch (e: Exception) {
                errors.add(server.name + ": " + (e.message ?: e.javaClass.simpleName))
            }
        }
        return Pair(tools, errors)
    }

    fun exposedName(index: Int, toolName: String): String {
        val safe = toolName.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
        return "mcp_" + index + "_" + safe
    }

    // Calls one tool and returns its text output. Errors come back as text.
    fun callTool(server: McpServer, toolName: String, argumentsJson: String): String {
        return try {
            val session = McpSession(server.url)
            session.initialize()
            val args = try {
                JSONObject(argumentsJson.ifBlank { "{}" })
            } catch (_: Exception) {
                JSONObject()
            }
            val params = JSONObject().put("name", toolName).put("arguments", args)
            val result = session.request("tools/call", params)
            val content = result.optJSONArray("content")
            val sb = StringBuilder()
            if (content != null) {
                for (i in 0 until content.length()) {
                    val item = content.optJSONObject(i) ?: continue
                    val type = item.optString("type", "")
                    if (type == "text") {
                        if (sb.isNotEmpty()) {
                            sb.append("\n")
                        }
                        sb.append(item.optString("text", ""))
                    } else {
                        if (sb.isNotEmpty()) {
                            sb.append("\n")
                        }
                        sb.append(item.toString())
                    }
                }
            }
            var text = sb.toString().trim()
            if (text.isEmpty()) {
                text = result.toString()
            }
            if (result.optBoolean("isError", false)) {
                "Error: " + text
            } else {
                text
            }
        } catch (e: Exception) {
            "Error: " + (e.message ?: e.javaClass.simpleName)
        }
    }
}

// One HTTP session with one MCP server.
private class McpSession(private val url: String) {

    private var sessionId: String? = null
    private var nextId = 1

    fun initialize() {
        val params = JSONObject()
            .put("protocolVersion", "2025-03-26")
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "AXL").put("version", "1.10"))
        request("initialize", params)
        // Notification. Some servers answer 202 with no body.
        try {
            send("notifications/initialized", null, null)
        } catch (_: Exception) {
        }
    }

    fun listTools(): JSONArray {
        val result = request("tools/list", JSONObject())
        return result.optJSONArray("tools") ?: JSONArray()
    }

    fun request(method: String, params: JSONObject): JSONObject {
        val id = nextId++
        val raw = send(method, params, id)
        val json = parseReply(raw ?: "", id)
            ?: throw IllegalStateException("Empty reply from server")
        val err = json.optJSONObject("error")
        if (err != null) {
            throw IllegalStateException(err.optString("message", "MCP error"))
        }
        return json.optJSONObject("result") ?: JSONObject()
    }

    private fun send(method: String, params: JSONObject?, id: Int?): String? {
        val payload = JSONObject()
        payload.put("jsonrpc", "2.0")
        if (id != null) {
            payload.put("id", id)
        }
        payload.put("method", method)
        if (params != null) {
            payload.put("params", params)
        }
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 45000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json, text/event-stream")
            sessionId?.let { conn.setRequestProperty("Mcp-Session-Id", it) }
            conn.outputStream.use { it.write(payload.toString().toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            val sid = conn.getHeaderField("Mcp-Session-Id") ?: conn.getHeaderField("mcp-session-id")
            if (!sid.isNullOrEmpty()) {
                sessionId = sid
            }
            if (code !in 200..299) {
                val err = try {
                    conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
                } catch (_: Exception) {
                    ""
                }
                throw IllegalStateException("HTTP $code" + if (err.isEmpty()) "" else " " + err.take(140))
            }
            if (id == null) {
                return null
            }
            return try {
                conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            } catch (_: Exception) {
                ""
            }
        } finally {
            conn.disconnect()
        }
    }

    // Reads a plain JSON reply or one sent as server-sent events.
    private fun parseReply(raw: String, id: Int): JSONObject? {
        val text = raw.trim()
        if (text.isEmpty()) {
            return null
        }
        if (text.startsWith("{")) {
            try {
                return JSONObject(text)
            } catch (_: Exception) {
            }
        }
        var fallback: JSONObject? = null
        for (line in text.split('\n')) {
            val t = line.trim()
            if (!t.startsWith("data:")) {
                continue
            }
            val body = t.substring(5).trim()
            if (body.isEmpty() || body == "[DONE]") {
                continue
            }
            try {
                val obj = JSONObject(body)
                fallback = obj
                if (obj.optInt("id", -1) == id) {
                    return obj
                }
            } catch (_: Exception) {
            }
        }
        return fallback
    }
}

// Tiny math evaluator for the calculate tool: + - * / and parentheses.
object Calc {

    fun eval(expr: String): Double? {
        return try {
            val p = Parser(expr)
            val v = p.expression()
            p.skip()
            if (!p.end()) null else if (v.isNaN() || v.isInfinite()) null else v
        } catch (_: Exception) {
            null
        }
    }

    private class Parser(private val s: String) {
        private var i = 0

        fun end(): Boolean = i >= s.length

        fun skip() {
            while (i < s.length && s[i].isWhitespace()) {
                i++
            }
        }

        private fun peek(): Char {
            skip()
            return if (i < s.length) s[i] else '\u0000'
        }

        fun expression(): Double {
            var v = term()
            while (true) {
                when (peek()) {
                    '+' -> {
                        i++
                        v += term()
                    }
                    '-' -> {
                        i++
                        v -= term()
                    }
                    else -> return v
                }
            }
        }

        private fun term(): Double {
            var v = factor()
            while (true) {
                when (peek()) {
                    '*' -> {
                        i++
                        v *= factor()
                    }
                    '/' -> {
                        i++
                        v /= factor()
                    }
                    else -> return v
                }
            }
        }

        private fun factor(): Double {
            when (peek()) {
                '+' -> {
                    i++
                    return factor()
                }
                '-' -> {
                    i++
                    return -factor()
                }
                '(' -> {
                    i++
                    val v = expression()
                    if (peek() != ')') {
                        throw IllegalArgumentException("missing )")
                    }
                    i++
                    return v
                }
                else -> {
                    val start = i
                    while (i < s.length && (s[i].isDigit() || s[i] == '.')) {
                        i++
                    }
                    if (start == i) {
                        throw IllegalArgumentException("bad number")
                    }
                    return s.substring(start, i).toDouble()
                }
            }
        }
    }
}
