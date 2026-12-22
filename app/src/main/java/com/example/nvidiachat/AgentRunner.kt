package com.example.nvidiachat

import com.axl.sdk.AxlClient
import com.axl.sdk.AxlToolCall
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// One step reported to the UI: label is the task word (READ, EDIT, BUILD,
// RUN, SCAN, THINK) and detail is the file or command it works on.
data class AgentEvent(val label: String, val detail: String, val kind: String)

// Result of one agent run.
data class AgentOutcome(
    val ok: Boolean,
    val text: String,
    val cancelled: Boolean = false,
    val retryable: Boolean = false
)

private const val AGENT_PROMPT =
    "You are AXL AGL, a coding agent on an Android phone. Your working folder is the app workspace. " +
        "Use the tools to list and read files, write and edit files, and run shell commands with sh. " +
        "You edit and build real files in the workspace. " +
        "Do not ask questions. When the task is done, reply with a short report of what you did."

private const val COMMAND_TIMEOUT_SEC = 60L
private const val MAX_TOOL_OUTPUT = 20000

// Runs a real tool loop: ask the model, run the file or shell tools it asks
// for, send the results back, and stop when the model gives the final reply.
class AgentRunner(
    private val client: AxlClient,
    private val model: String,
    private val workDir: File,
    private val maxSteps: Int = 16
) {
    fun run(past: List<Pair<String, String>>, task: String, onEvent: (AgentEvent) -> Unit): AgentOutcome {
        workDir.mkdirs()
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", AGENT_PROMPT))
        for ((role, content) in past) {
            messages.put(JSONObject().put("role", role).put("content", content))
        }
        messages.put(JSONObject().put("role", "user").put("content", task))

        var lastText = ""
        for (step in 1..maxSteps) {
            onEvent(AgentEvent("THINK", "", "think"))
            val turn = client.complete(model, messages, toolDefinitions())
            if (turn.cancelled) {
                return AgentOutcome(false, lastText, cancelled = true)
            }
            if (!turn.ok) {
                return AgentOutcome(false, turn.text, retryable = turn.retryable)
            }
            lastText = turn.text
            if (turn.toolCalls.isEmpty()) {
                return AgentOutcome(true, turn.text.ifEmpty { "Done." })
            }

            // Keep the assistant message, then add one result per tool call.
            val assistant = JSONObject()
            assistant.put("role", "assistant")
            assistant.put("content", turn.text)
            val callsJson = JSONArray()
            for (call in turn.toolCalls) {
                callsJson.put(
                    JSONObject()
                        .put("id", call.id)
                        .put("type", "function")
                        .put("function", JSONObject().put("name", call.name).put("arguments", call.arguments))
                )
            }
            assistant.put("tool_calls", callsJson)
            messages.put(assistant)

            for (call in turn.toolCalls) {
                val label = taskLabel(call)
                val detail = taskDetail(call)
                onEvent(AgentEvent(label, detail, "tool"))
                val result = runTool(call, workDir)
                messages.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", call.id)
                        .put("content", result)
                )
            }
        }
        return AgentOutcome(false, "Stopped after " + maxSteps + " steps without a final reply.")
    }
}

// Maps a tool call to the task word shown in the UI and the background.
private fun taskLabel(call: AxlToolCall): String {
    val args = parseArgs(call.arguments)
    return when (call.name) {
        "run_command" -> {
            val cmd = args.optString("command", "").lowercase()
            val buildWords = listOf(
                "build", "gradle", "make", "cmake", "npm", "yarn", "pnpm", "pip", "gcc",
                "clang", "javac", "kotlinc", "cargo", "go build", "cobc", "ant", "mvn"
            )
            if (buildWords.any { cmd.contains(it) }) "BUILD" else "RUN"
        }
        "write_file", "replace_in_file" -> "EDIT"
        "read_file" -> "READ"
        "list_dir" -> "SCAN"
        else -> "RUN"
    }
}

private fun taskDetail(call: AxlToolCall): String {
    val args = parseArgs(call.arguments)
    return when (call.name) {
        "run_command" -> args.optString("command", "").lineSequence().firstOrNull()?.trim() ?: ""
        "read_file", "write_file", "replace_in_file" -> args.optString("path", "").trim()
        "list_dir" -> args.optString("path", ".").trim().ifEmpty { "." }
        else -> ""
    }
}

private fun parseArgs(raw: String): JSONObject {
    return try {
        JSONObject(raw)
    } catch (_: Exception) {
        JSONObject()
    }
}

// Tool definitions sent to the model in the OpenAI format.
private fun toolDefinitions(): JSONArray {
    fun tool(name: String, description: String, props: Map<String, Pair<String, String>>, required: List<String>): JSONObject {
        val properties = JSONObject()
        for ((key, value) in props) {
            properties.put(key, JSONObject().put("type", value.first).put("description", value.second))
        }
        val schema = JSONObject().put("type", "object").put("properties", properties)
        schema.put("required", JSONArray(required))
        return JSONObject()
            .put("type", "function")
            .put("function", JSONObject().put("name", name).put("description", description).put("parameters", schema))
    }

    val tools = JSONArray()
    tools.put(
        tool(
            "run_command",
            "Run a shell command with sh in the working directory. Returns the output and the exit code. Use this to build, test and inspect.",
            mapOf("command" to ("string" to "Shell command to run.")),
            listOf("command")
        )
    )
    tools.put(
        tool(
            "read_file",
            "Read a text file. Relative paths start at the working directory.",
            mapOf("path" to ("string" to "File path to read.")),
            listOf("path")
        )
    )
    tools.put(
        tool(
            "write_file",
            "Create or overwrite a text file. Makes parent folders when needed. Use this to edit code and other text.",
            mapOf(
                "path" to ("string" to "File path to write."),
                "content" to ("string" to "Full text of the file.")
            ),
            listOf("path", "content")
        )
    )
    tools.put(
        tool(
            "replace_in_file",
            "Replace text inside an existing text file. Give the exact old text and the new text.",
            mapOf(
                "path" to ("string" to "File path to edit."),
                "old_text" to ("string" to "Exact text to find."),
                "new_text" to ("string" to "Text to put in its place.")
            ),
            listOf("path", "old_text", "new_text")
        )
    )
    tools.put(
        tool(
            "list_dir",
            "List the names in a folder. Relative paths start at the working directory. Use . for the working directory.",
            mapOf("path" to ("string" to "Folder path. Use . for the working directory.")),
            emptyList()
        )
    )
    return tools
}

// Runs one tool call and returns the text that goes back to the model.
private fun runTool(call: AxlToolCall, workDir: File): String {
    val args = parseArgs(call.arguments)
    return try {
        when (call.name) {
            "run_command" -> {
                val command = args.optString("command", "").trim()
                if (command.isEmpty()) "Error: no command given." else runCommand(command, workDir)
            }
            "read_file" -> {
                val path = args.optString("path", "").trim()
                val file = resolvePath(path, workDir)
                when {
                    path.isEmpty() -> "Error: no path given."
                    !file.exists() -> "Error: file not found: " + path
                    file.isDirectory -> "Error: this is a folder: " + path
                    else -> {
                        val text = file.readText()
                        if (text.length > 100000) text.substring(0, 100000) + "\n[cut]" else text
                    }
                }
            }
            "write_file" -> {
                val path = args.optString("path", "").trim()
                val content = args.optString("content", "")
                val file = resolvePath(path, workDir)
                if (path.isEmpty()) {
                    "Error: no path given."
                } else {
                    file.parentFile?.mkdirs()
                    file.writeText(content)
                    "Wrote " + file.length() + " bytes to " + path
                }
            }
            "replace_in_file" -> {
                val path = args.optString("path", "").trim()
                val oldText = args.optString("old_text", "")
                val newText = args.optString("new_text", "")
                val file = resolvePath(path, workDir)
                when {
                    path.isEmpty() -> "Error: no path given."
                    oldText.isEmpty() -> "Error: old_text is empty."
                    !file.exists() -> "Error: file not found: " + path
                    file.isDirectory -> "Error: this is a folder: " + path
                    else -> {
                        val before = file.readText()
                        if (!before.contains(oldText)) {
                            "Error: old_text not found in " + path
                        } else {
                            val count = Regex(Regex.escape(oldText)).findAll(before).count()
                            val after = before.replace(oldText, newText)
                            file.writeText(after)
                            "Replaced " + count + " place(s) in " + path
                        }
                    }
                }
            }
            "list_dir" -> {
                val path = args.optString("path", ".")
                val dir = resolvePath(path.ifEmpty { "." }, workDir)
                when {
                    !dir.exists() -> "Error: folder not found: " + path
                    !dir.isDirectory -> "Error: this is a file: " + path
                    else -> {
                        val names = dir.list()?.sorted() ?: emptyList()
                        if (names.isEmpty()) "(empty folder)" else names.joinToString("\n")
                    }
                }
            }
            else -> "Error: unknown tool: " + call.name
        }
    } catch (e: Exception) {
        "Error: " + (e.message ?: e.javaClass.simpleName)
    }
}

private fun resolvePath(path: String, workDir: File): File {
    val f = File(path)
    return if (f.isAbsolute) f else File(workDir, path)
}

// Runs a shell command with sh in the working folder. Stops it after the timeout.
private fun runCommand(command: String, workDir: File): String {
    return try {
        val pb = ProcessBuilder("/system/bin/sh", "-c", command)
        pb.directory(workDir)
        pb.redirectErrorStream(true)
        val process = pb.start()
        try {
            process.outputStream.close()
        } catch (_: Exception) {
        }
        val out = StringBuilder()
        val reader = Thread {
            try {
                process.inputStream.bufferedReader().use { r ->
                    val buf = CharArray(4096)
                    while (true) {
                        val n = r.read(buf)
                        if (n < 0) {
                            break
                        }
                        synchronized(out) {
                            if (out.length < MAX_TOOL_OUTPUT) {
                                out.append(buf, 0, n)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        reader.isDaemon = true
        reader.start()
        val exitLatch = CountDownLatch(1)
        val waiter = Thread {
            try {
                process.waitFor()
            } catch (_: Exception) {
            }
            exitLatch.countDown()
        }
        waiter.isDaemon = true
        waiter.start()
        val finished = exitLatch.await(COMMAND_TIMEOUT_SEC, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            reader.join(500)
            val text = synchronized(out) { out.toString() }.trim()
            return (text + "\n[timeout after " + COMMAND_TIMEOUT_SEC + "s]").trim()
        }
        reader.join(1000)
        val code = try {
            process.exitValue()
        } catch (_: Exception) {
            -1
        }
        val text = synchronized(out) { out.toString() }.trim()
        if (text.isEmpty()) {
            "(no output, exit code " + code + ")"
        } else {
            text + "\n[exit code " + code + "]"
        }
    } catch (e: Exception) {
        "Error: " + (e.message ?: e.javaClass.simpleName)
    }
}
