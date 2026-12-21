package com.axl.cli

import com.axl.sdk.AxlClient
import com.axl.sdk.AxlMessage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Properties
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

private const val VERSION = "2.0"
private const val SYSTEM_PROMPT = "You are a helpful assistant. Give short, clear answers."
private const val MAX_MESSAGES = 20
private const val DEFAULT_SESSION = "default"

private class Options {
    var model: String? = null
    var key: String? = null
    var baseUrl: String? = null
    var session: String? = null
    var maxTasks: Int = 6
    var maxSteps: Int = 12
    val rest = ArrayList<String>()
}

// Shared with the Ctrl+C hook. The hook cancels the active request and saves the chat.
internal object RunState {
    val activeClient = AtomicReference<AxlClient?>()

    @Volatile
    var interrupted = false

    @Volatile
    var onInterrupt: (() -> Unit)? = null
}

fun main(args: Array<String>) {
    val opts = Options()
    var command = ""
    var i = 0
    while (i < args.size) {
        when (val a = args[i]) {
            "-h", "--help" -> {
                printHelp()
                return
            }
            "-v", "--version" -> {
                println("AXL CLI $VERSION")
                return
            }
            "-m", "--model" -> if (i + 1 < args.size) opts.model = args[++i]
            "-k", "--key" -> if (i + 1 < args.size) opts.key = args[++i]
            "--base-url" -> if (i + 1 < args.size) opts.baseUrl = args[++i]
            "-s", "--session" -> if (i + 1 < args.size) opts.session = args[++i]
            "--max-tasks" -> if (i + 1 < args.size) args[++i].toIntOrNull()?.let { opts.maxTasks = it.coerceIn(1, 20) }
            "--steps" -> if (i + 1 < args.size) args[++i].toIntOrNull()?.let { opts.maxSteps = it.coerceIn(1, 50) }
            else -> if (command.isEmpty() && !a.startsWith("-")) command = a else opts.rest.add(a)
        }
        i++
    }

    Runtime.getRuntime().addShutdownHook(Thread({
        RunState.interrupted = true
        try {
            RunState.activeClient.get()?.cancel()
        } catch (_: Exception) {
        }
        try {
            RunState.onInterrupt?.invoke()
        } catch (_: Exception) {
        }
    }, "axl-interrupt"))

    val config = loadConfig()
    val baseUrl = opts.baseUrl ?: AxlClient.BASE_URL
    when (command) {
        "help" -> printHelp()
        "auth" -> {
            val given = opts.key ?: opts.rest.firstOrNull()
            if (given.isNullOrBlank()) {
                println("Usage: axl auth <api-key>")
                exitProcess(1)
            }
            val model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
            saveConfig(given.trim(), model)
            println("Key saved to " + configFile().path)
        }
        "models" -> {
            val key = apiKeyOf(opts, config)
            if (key.isEmpty()) {
                missingKey()
                return
            }
            val res = AxlClient(key, baseUrl).listModels()
            if (!res.ok) {
                println("Error: " + res.error)
                exitProcess(1)
            }
            saveModelsCache(res.models)
            for (m in res.models) {
                println(m)
            }
        }
        "test" -> {
            val key = apiKeyOf(opts, config)
            if (key.isEmpty()) {
                missingKey()
                return
            }
            val model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
            val res = AxlClient(key, baseUrl).testKey(model)
            if (res.ok) {
                println(res.text)
            } else {
                println("Error: " + res.text)
                exitProcess(1)
            }
        }
        "run" -> {
            val prompt = opts.rest.joinToString(" ").trim().ifEmpty { pipedPrompt() ?: "" }
            if (prompt.isEmpty()) {
                println("Usage: axl run \"your prompt\"")
                println("Or pipe the prompt: echo \"your prompt\" | axl")
                exitProcess(1)
            }
            val key = apiKeyOf(opts, config)
            if (key.isEmpty()) {
                missingKey()
                return
            }
            val model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
            runOnce(prompt, key, model, baseUrl)
        }
        "harness", "agent" -> {
            val task = opts.rest.joinToString(" ").trim().ifEmpty { pipedPrompt() ?: "" }
            if (task.isEmpty()) {
                println("Usage: axl harness \"your task\"")
                exitProcess(1)
            }
            val key = apiKeyOf(opts, config)
            if (key.isEmpty()) {
                missingKey()
                return
            }
            val model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
            val cfg = AgentConfig(key, model, baseUrl, File(System.getProperty("user.dir")), opts.maxSteps)
            val outcome = AgentHarness(cfg).run(task)
            if (outcome.cancelled) {
                exitProcess(130)
            }
            println()
            if (outcome.ok) {
                println(outcome.summary)
            } else {
                println(outcome.summary)
                exitProcess(1)
            }
        }
        "boss" -> {
            val goal = opts.rest.joinToString(" ").trim().ifEmpty { pipedPrompt() ?: "" }
            if (goal.isEmpty()) {
                println("Usage: axl boss \"your goal\"")
                exitProcess(1)
            }
            val key = apiKeyOf(opts, config)
            if (key.isEmpty()) {
                missingKey()
                return
            }
            val model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
            val cfg = AgentConfig(key, model, baseUrl, File(System.getProperty("user.dir")), opts.maxSteps)
            exitProcess(runBoss(cfg, goal, opts.maxTasks))
        }
        "completion" -> {
            val shell = opts.rest.firstOrNull()?.lowercase()
                ?: if ((System.getenv("SHELL") ?: "").contains("zsh")) "zsh" else "bash"
            if (shell != "bash" && shell != "zsh") {
                println("Usage: axl completion [bash|zsh]")
                exitProcess(1)
            }
            val script = completionScript(shell)
            if (script == null) {
                println("Could not load the completion script for $shell.")
                exitProcess(1)
            }
            print(script)
        }
        // Hidden helper commands for the bash and zsh completion scripts.
        "__models" -> {
            val f = modelsCacheFile()
            if (f.exists()) {
                f.forEachLine { line ->
                    val id = line.trim()
                    if (id.isNotEmpty()) {
                        println(id)
                    }
                }
            }
        }
        "__sessions" -> {
            val dir = File(configFile().parentFile, "sessions")
            val names = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
                ?.map { it.name.removeSuffix(".json") }
                ?.sorted()
                ?: emptyList()
            for (n in names) {
                println(n)
            }
        }
        "chat", "" -> {
            val piped = pipedPrompt()
            val key = apiKeyOf(opts, config)
            if (key.isEmpty()) {
                missingKey()
                return
            }
            val model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
            if (piped != null) {
                runOnce(piped, key, model, baseUrl)
            } else {
                startChat(opts, key, config, baseUrl)
            }
        }
        else -> {
            println("Unknown command: $command")
            printHelp()
            exitProcess(1)
        }
    }
}

// Returns the text from standard input when it comes from a pipe or a file.
// Returns null when standard input is a terminal.
private fun pipedPrompt(): String? {
    if (System.console() != null) {
        return null
    }
    val text = System.`in`.bufferedReader().readText().trim()
    return text.ifEmpty { null }
}

private fun runOnce(prompt: String, key: String, model: String, baseUrl: String) {
    val messages = listOf(AxlMessage("system", SYSTEM_PROMPT), AxlMessage("user", prompt))
    val printer = StreamPrinter()
    val client = AxlClient(key, baseUrl)
    RunState.activeClient.set(client)
    val res = try {
        client.chat(model, messages, onDelta = printer::show)
    } finally {
        RunState.activeClient.set(null)
    }
    println()
    if (res.cancelled || RunState.interrupted) {
        return
    }
    if (!res.ok) {
        println("Error: " + res.text)
        exitProcess(1)
    }
}

private fun startChat(opts: Options, key: String, config: Properties, baseUrl: String) {
    val session = opts.session?.trim()?.ifEmpty { null } ?: DEFAULT_SESSION
    val saved = loadSession(session)
    var model = opts.model ?: saved?.first ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
    val messages = ArrayList<AxlMessage>()
    messages.add(AxlMessage("system", SYSTEM_PROMPT))
    saved?.second?.let { messages.addAll(it) }
    val partial = AtomicReference("")

    RunState.onInterrupt = {
        val p = partial.get().trim()
        synchronized(messages) {
            if (p.isNotEmpty() && messages.lastOrNull()?.role == "user") {
                messages.add(AxlMessage("assistant", p))
            }
            saveSession(session, model, messages)
        }
    }

    println("AXL CLI $VERSION")
    println("Model: $model")
    println("Session: $session (${messages.size - 1} saved messages)")
    println("Type /help for commands, /exit to quit. Ctrl+C stops a reply.")
    val reader = System.`in`.bufferedReader()
    while (true) {
        print("\nyou> ")
        System.out.flush()
        val line = reader.readLine() ?: break
        val text = line.trim()
        if (text.isEmpty()) {
            continue
        }
        if (text == "/exit" || text == "/quit") {
            break
        }
        if (text == "/help") {
            printChatHelp()
            continue
        }
        if (text == "/new") {
            while (messages.size > 1) {
                messages.removeAt(messages.size - 1)
            }
            partial.set("")
            saveSession(session, model, messages)
            println("New chat.")
            continue
        }
        if (text == "/model" || text.startsWith("/model ")) {
            val arg = text.removePrefix("/model").trim()
            if (arg.isNotEmpty()) {
                model = arg
                saveConfig(null, model)
                saveSession(session, model, messages)
                println("Model set to $model")
            } else {
                println("Model: $model")
            }
            continue
        }
        if (text == "/models") {
            val res = AxlClient(key, baseUrl).listModels()
            if (!res.ok) {
                println("Error: " + res.error)
            } else {
                saveModelsCache(res.models)
                for (m in res.models) {
                    println(m)
                }
            }
            continue
        }
        if (text.startsWith("/")) {
            println("Unknown command. Type /help.")
            continue
        }

        messages.add(AxlMessage("user", text))
        print("ai>  ")
        System.out.flush()
        partial.set("")
        val printer = StreamPrinter()
        val client = AxlClient(key, baseUrl)
        RunState.activeClient.set(client)
        val res = try {
            client.chat(model, messages, onDelta = {
                partial.set(it)
                printer.show(it)
            })
        } finally {
            RunState.activeClient.set(null)
        }
        println()
        if (RunState.interrupted || res.cancelled) {
            // The Ctrl+C hook already saved the partial reply to the session.
            return
        }
        if (res.ok) {
            messages.add(AxlMessage("assistant", res.text))
            while (messages.size > MAX_MESSAGES + 1) {
                messages.removeAt(1)
            }
            saveSession(session, model, messages)
        } else {
            println("Error: " + res.text)
            messages.removeAt(messages.size - 1)
        }
    }
    RunState.onInterrupt = null
    println("Bye.")
}

// Prints only the new part of the reply text.
private class StreamPrinter {
    private var lastLength = 0

    fun show(full: String) {
        if (full.length > lastLength) {
            print(full.substring(lastLength))
            System.out.flush()
            lastLength = full.length
        }
    }
}

private fun apiKeyOf(opts: Options, config: Properties): String {
    return opts.key ?: System.getenv("NVIDIA_API_KEY") ?: config.getProperty("api_key") ?: ""
}

private fun configFile(): File = File(System.getProperty("user.home"), ".config/axl/config.properties")

private fun modelsCacheFile(): File = File(configFile().parentFile, "models.txt")

// Saves the model IDs so that shell completion works without a network call.
private fun saveModelsCache(models: List<String>) {
    try {
        val f = modelsCacheFile()
        f.parentFile?.mkdirs()
        f.writeText(models.joinToString("\n") + "\n")
        restrict(f)
    } catch (_: Exception) {
    }
}

private fun completionScript(shell: String): String? {
    val name = "/completion/axl.$shell"
    return Options::class.java.getResourceAsStream(name)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
}

private fun sessionFile(name: String): File {
    val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { DEFAULT_SESSION }
    return File(configFile().parentFile, "sessions/$safe.json")
}

private fun loadSession(name: String): Pair<String?, List<AxlMessage>>? {
    val f = sessionFile(name)
    if (!f.exists()) {
        return null
    }
    return try {
        val o = JSONObject(f.readText())
        val arr = o.optJSONArray("messages") ?: JSONArray()
        val list = ArrayList<AxlMessage>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val role = m.optString("role", "")
            val content = m.optString("content", "")
            if (role.isNotEmpty() && content.isNotEmpty()) {
                list.add(AxlMessage(role, content))
            }
        }
        val model = o.optString("model", "").ifEmpty { null }
        model to list
    } catch (_: Exception) {
        null
    }
}

private fun saveSession(name: String, model: String, messages: List<AxlMessage>) {
    synchronized(messages) {
        try {
            val arr = JSONArray()
            for (m in messages) {
                if (m.role == "system") {
                    continue
                }
                arr.put(JSONObject().put("role", m.role).put("content", m.content))
            }
            val o = JSONObject().put("model", model).put("messages", arr)
            val f = sessionFile(name)
            f.parentFile?.mkdirs()
            f.writeText(o.toString())
            restrict(f)
        } catch (e: Exception) {
            println("Could not save session: " + e.message)
        }
    }
}

private fun restrict(f: File) {
    // Only the owner can read or write the file.
    f.setReadable(false, false)
    f.setReadable(true, true)
    f.setWritable(false, false)
    f.setWritable(true, true)
}

private fun loadConfig(): Properties {
    val p = Properties()
    val f = configFile()
    if (f.exists()) {
        try {
            f.inputStream().use { p.load(it) }
        } catch (_: Exception) {
        }
    }
    return p
}

private fun saveConfig(key: String?, model: String) {
    val p = loadConfig()
    if (key != null) {
        p.setProperty("api_key", key)
    }
    p.setProperty("model", model)
    val f = configFile()
    try {
        f.parentFile?.mkdirs()
        f.outputStream().use { p.store(it, "AXL config") }
        restrict(f)
    } catch (e: Exception) {
        println("Could not save config: " + e.message)
    }
}

private fun missingKey() {
    println("No API key. Set it with: axl auth <api-key>")
    println("Or set the NVIDIA_API_KEY environment variable.")
    exitProcess(1)
}

private fun printHelp() {
    println(
        """
        AXL CLI $VERSION - chat with NVIDIA models from the terminal.

        Usage:
          axl [chat]                Start an interactive chat
          echo "prompt" | axl       Send a piped prompt and print the reply
          axl run "prompt"          Send one prompt and print the reply
          axl models                List model IDs from NVIDIA
          axl test                  Check the key and the selected model
          axl auth <api-key>        Save the NVIDIA API key on this machine
          axl harness "task"        Run one agent with tools (files and shell commands)
          axl boss "goal"           Boss plans tasks and runs one agent for each task
          axl completion [bash|zsh] Print the shell completion script
          axl help                  Show this help
          axl version               Show the version

        Options:
          -m, --model <id>          Use this model for this run
          -k, --key <key>           Use this API key for this run
          -s, --session <name>      Use a saved chat session (default: default)
          --base-url <url>          Use another API base URL
          --max-tasks <n>           Max tasks for axl boss (default: 6)
          --steps <n>               Max steps for one agent (default: 12)

        The key is read from --key, then NVIDIA_API_KEY, then the config file.
        Chat sessions are saved in ~/.config/axl/sessions and resume on the next start.
        Press Ctrl+C during a reply to stop it. The partial reply stays in the session.
        """.trimIndent()
    )
}

private fun printChatHelp() {
    println(
        """
        Commands:
          /model [id]   Show the model, or switch to another model
          /models       List model IDs from NVIDIA
          /new          Start a new chat in this session
          /help         Show this help
          /exit         Quit

        Ctrl+C stops the reply in progress. Press Ctrl+C at the prompt to quit.
        """.trimIndent()
    )
}
