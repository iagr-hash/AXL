package com.axl.cli

import com.axl.sdk.AxlClient
import com.axl.sdk.AxlToolCall
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

private const val WORKER_PROMPT =
    "You are an AXL worker agent. Complete the task in the current working directory. " +
        "Use the tools to read files, write files, list folders and run shell commands. " +
        "Do not ask questions. When the task is done, reply with a short report of what you did and what you found."

private const val BOSS_PLAN_PROMPT =
    "You are the boss of a small team of worker agents. Break the goal into a short list of tasks that can run " +
        "one after another in the same working directory. Use at most %d tasks. " +
        "Reply with JSON only, no code fences, in this shape: " +
        "{\"tasks\":[{\"title\":\"short title\",\"prompt\":\"full instructions for one worker\"}]}"

private const val BOSS_FINAL_PROMPT =
    "You are the boss of a small team of worker agents. Below are the goal and the reports from each worker. " +
        "Give one short, clear final answer for the user. Say what was done and anything still open."

private const val COMMAND_TIMEOUT_SEC = 60L
private const val MAX_TOOL_OUTPUT = 20000

/** Settings for one harness run. */
class AgentConfig(
    val key: String,
    val model: String,
    val baseUrl: String,
    val workDir: File,
    val maxSteps: Int = 12
)

/** Result of one harness run. */
data class AgentOutcome(
    val ok: Boolean,
    val summary: String,
    val steps: Int,
    val cancelled: Boolean = false
)

// The harness runs a loop: ask the model, run the tools it asks for, send the
// tool results back, and stop when the model gives a reply with no tool calls.
class AgentHarness(private val cfg: AgentConfig) {

    fun run(task: String): AgentOutcome {
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", WORKER_PROMPT))
        messages.put(JSONObject().put("role", "user").put("content", task))

        var lastText = ""
        for (step in 1..cfg.maxSteps) {
            if (RunState.interrupted) {
                return AgentOutcome(false, lastText, step - 1, cancelled = true)
            }
            val client = AxlClient(cfg.key, cfg.baseUrl)
            RunState.activeClient.set(client)
            val turn = try {
                client.completeWithWatchdog(cfg.model, messages, toolDefinitions())
            } finally {
                RunState.activeClient.set(null)
            }
            if (turn.cancelled || RunState.interrupted) {
                return AgentOutcome(false, lastText, step, cancelled = true)
            }
            if (!turn.ok) {
                return AgentOutcome(false, "Error: " + turn.text, step)
            }
            if (turn.toolCalls.isEmpty()) {
                return AgentOutcome(true, turn.text, step)
            }

            // Keep the assistant message, then add one result message per tool call.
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
                println("[tool] " + call.name + " " + shortArgs(call.arguments))
                val result = runTool(call, cfg.workDir)
                messages.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", call.id)
                        .put("content", result)
                )
            }
        }
        return AgentOutcome(false, "Stopped after " + cfg.maxSteps + " steps without a final reply.", cfg.maxSteps)
    }
}

// Runs the boss: plan the goal, start one worker harness per task, then summarize.
fun runBoss(cfg: AgentConfig, goal: String, maxTasks: Int): Int {
    println("[boss] Planning tasks...")
    val planMessages = JSONArray()
    planMessages.put(JSONObject().put("role", "system").put("content", BOSS_PLAN_PROMPT.format(maxTasks)))
    planMessages.put(JSONObject().put("role", "user").put("content", goal))
    val planClient = AxlClient(cfg.key, cfg.baseUrl)
    RunState.activeClient.set(planClient)
    val planTurn = try {
        planClient.completeWithWatchdog(cfg.model, planMessages)
    } finally {
        RunState.activeClient.set(null)
    }
    if (planTurn.cancelled || RunState.interrupted) {
        return 130
    }
    if (!planTurn.ok) {
        println("Error: " + planTurn.text)
        return 1
    }

    val tasks = parseTasks(planTurn.text, maxTasks)
    if (tasks.isEmpty()) {
        println("[boss] Could not read a task list. Running the goal as one task.")
        tasks.add(Pair("Task", goal))
    }
    println("[boss] " + tasks.size + " task(s).")

    val reports = ArrayList<String>()
    for ((index, task) in tasks.withIndex()) {
        val number = index + 1
        println()
        println("[boss] Task " + number + "/" + tasks.size + ": " + task.first)
        val taskPrompt = "Goal: " + goal + "\n\nYour task (" + number + "/" + tasks.size + "): " + task.first +
            "\n" + task.second
        val outcome = AgentHarness(cfg).run(taskPrompt)
        if (outcome.cancelled) {
            println("[boss] Stopped.")
            return 130
        }
        val report = if (outcome.ok) outcome.summary else "Failed: " + outcome.summary
        println("[boss] Task " + number + " done in " + outcome.steps + " step(s).")
        reports.add("Task " + number + ": " + task.first + "\n" + report)
    }

    println()
    println("[boss] Writing the final answer...")
    val finalClient = AxlClient(cfg.key, cfg.baseUrl)
    val finalMessages = JSONArray()
    finalMessages.put(JSONObject().put("role", "system").put("content", BOSS_FINAL_PROMPT))
    finalMessages.put(
        JSONObject().put("role", "user")
            .put("content", "Goal: " + goal + "\n\nWorker reports:\n" + reports.joinToString("\n\n"))
    )
    RunState.activeClient.set(finalClient)
    val finalTurn = try {
        finalClient.completeWithWatchdog(cfg.model, finalMessages)
    } finally {
        RunState.activeClient.set(null)
    }
    println()
    if (finalTurn.ok) {
        println(finalTurn.text)
    } else {
        println("Final answer failed: " + finalTurn.text)
        println()
        println(reports.joinToString("\n\n"))
    }
    return 0
}

// Reads the JSON task list from the boss reply. Accepts text around the JSON.
private fun parseTasks(text: String, maxTasks: Int): MutableList<Pair<String, String>> {
    val result = ArrayList<Pair<String, String>>()
    val start = text.indexOf('{')
    val end = text.lastIndexOf('}')
    if (start < 0 || end <= start) {
        return result
    }
    try {
        val obj = JSONObject(text.substring(start, end + 1))
        val arr = obj.optJSONArray("tasks") ?: return result
        for (i in 0 until arr.length()) {
            if (result.size >= maxTasks) {
                break
            }
            val t = arr.optJSONObject(i) ?: continue
            val title = t.optString("title", "").trim().ifEmpty { "Task " + (i + 1) }
            val prompt = t.optString("prompt", "").trim().ifEmpty { title }
            result.add(title to prompt)
        }
    } catch (_: Exception) {
    }
    return result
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
            "Run a shell command in the working directory. Returns the output and the exit code.",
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
            "Create or overwrite a text file. Makes parent folders when needed.",
            mapOf(
                "path" to ("string" to "File path to write."),
                "content" to ("string" to "Full text of the file.")
            ),
            listOf("path", "content")
        )
    )
    tools.put(
        tool(
            "list_dir",
            "List the names in a folder. Relative paths start at the working directory.",
            mapOf("path" to ("string" to "Folder path. Use . for the working directory.")),
            emptyList()
        )
    )
    return tools
}

// Runs one tool call and returns the text that goes back to the model.
private fun runTool(call: AxlToolCall, workDir: File): String {
    val args = try {
        JSONObject(call.arguments)
    } catch (_: Exception) {
        JSONObject()
    }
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
            "list_dir" -> {
                val path = args.optString("path", ".")
                val dir = resolvePath(path.ifEmpty { "." }, workDir)
                if (!dir.exists()) {
                    "Error: folder not found: " + path
                } else if (!dir.isDirectory) {
                    "Error: this is a file: " + path
                } else {
                    val names = dir.list()?.sorted() ?: emptyList()
                    if (names.isEmpty()) "(empty folder)" else names.joinToString("\n")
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

private fun shortArgs(args: String): String {
    val flat = args.replace("\n", " ").trim()
    return if (flat.length > 160) flat.substring(0, 160) + "..." else flat
}

private fun runCommand(command: String, workDir: File): String {
    return try {
        val pb = ProcessBuilder("bash", "-lc", command)
        pb.directory(workDir)
        pb.redirectErrorStream(true)
        val process = pb.start()
        process.outputStream.close()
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
        val done = process.waitFor(COMMAND_TIMEOUT_SEC, TimeUnit.SECONDS)
        if (!done) {
            process.destroyForcibly()
            reader.join(500)
            val text = synchronized(out) { out.toString() }.trim()
            return (text + "\n[timeout after " + COMMAND_TIMEOUT_SEC + "s]").trim()
        }
        reader.join(1000)
        val text = synchronized(out) { out.toString() }.trim()
        if (text.isEmpty()) {
            "(no output, exit code " + process.exitValue() + ")"
        } else {
            text + "\n[exit code " + process.exitValue() + "]"
        }
    } catch (e: Exception) {
        "Error: " + (e.message ?: e.javaClass.simpleName)
    }
}
