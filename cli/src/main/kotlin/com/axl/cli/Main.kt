package com.axl.cli

import com.axl.sdk.AxlClient
import com.axl.sdk.AxlMessage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Properties
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

internal const val VERSION = "2.2"
internal const val BRAND = "AXL AGL"
internal const val SYSTEM_PROMPT = "You are a helpful assistant. Give short, clear answers."
internal const val MAX_MESSAGES = 20
internal const val DEFAULT_SESSION = "default"

internal class Options {
    var plain = false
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
                println("$BRAND CLI $VERSION")
                return
            }
            "-m", "--model" -> if (i + 1 < args.size) opts.model = args[++i]
            "-k", "--key" -> if (i + 1 < args.size) opts.key = args[++i]
            "--base-url" -> if (i + 1 < args.size) opts.baseUrl = args[++i]
            "-s", "--session" -> if (i + 1 < args.size) opts.session = args[++i]
            "--max-tasks" -> if (i + 1 < args.size) args[++i].toIntOrNull()?.let { opts.maxTasks = it.coerceIn(1, 20) }
            "--steps" -> if (i + 1 < args.size) args[++i].toIntOrNull()?.let { opts.maxSteps = it.coerceIn(1, 50) }
            "--plain" -> opts.plain = true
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
    val providers = ProviderStore()
    val endpoint = resolveEndpoint(opts, config, providers)
    val baseUrl = endpoint.second

    when (command) {
        "help" -> printHelp()
        "version" -> println("$BRAND CLI $VERSION")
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
            if (endpoint.first.isEmpty()) {
                missingKey()
                return
            }
            val res = AxlClient(endpoint.first, baseUrl).listModels()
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
            if (endpoint.first.isEmpty()) {
                missingKey()
                return
            }
            val model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
            val res = AxlClient(endpoint.first, baseUrl).testKey(model)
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
            if (endpoint.first.isEmpty()) {
                missingKey()
                return
            }
            val model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
            runOnce(prompt = prompt, key = endpoint.first, baseUrl = baseUrl, model = model)
        }
        "harness", "agent" -> {
            val task = opts.rest.joinToString(" ").trim().ifEmpty { pipedPrompt() ?: "" }
            if (task.isEmpty()) {
                println("Usage: axl harness \"your task\"")
                exitProcess(1)
            }
            if (endpoint.first.isEmpty()) {
                missingKey()
                return
            }
            val model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
            val cfg = AgentConfig(endpoint.first, model, baseUrl, File(System.getProperty("user.dir")), opts.maxSteps)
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
            if (endpoint.first.isEmpty()) {
                missingKey()
                return
            }
            val model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
            val cfg = AgentConfig(endpoint.first, model, baseUrl, File(System.getProperty("user.dir")), opts.maxSteps)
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
            for (n in sessionNames()) {
                println(n)
            }
        }
        "chat", "" -> {
            val piped = pipedPrompt()
            if (piped != null) {
                if (endpoint.first.isEmpty()) {
                    missingKey()
                    return
                }
                val model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
                runOnce(prompt = piped, key = endpoint.first, baseUrl = endpoint.second, model = model)
            } else {
                startChat(opts, config, providers, endpoint)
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

private fun runOnce(prompt: String, key: String, baseUrl: String, model: String) {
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

// Interactive chat loop with slash commands. The chat state lives here.
private fun startChat(opts: Options, config: Properties, providers: ProviderStore, endpoint: Pair<String, String>) {
    val interactive = System.console() != null && System.getenv("TERM") != "dumb" &&
        !opts.plain && System.getenv("AXL_PLAIN").isNullOrEmpty() && isTty()
    if (interactive) {
        TuiChat(opts, config, providers, endpoint).run()
        return
    }
    startPlainChat(opts, config, providers, endpoint)
}

private fun isTty(): Boolean {
    return try {
        val p = ProcessBuilder("/bin/sh", "-c", "[ -t 0 ] && [ -t 1 ]").inheritIO().start()
        p.waitFor() == 0
    } catch (_: Exception) {
        false
    }
}

internal fun startPlainChat(opts: Options, config: Properties, providers: ProviderStore, endpoint: Pair<String, String>) {
    val session = opts.session?.trim()?.ifEmpty { null } ?: DEFAULT_SESSION
    val saved = loadSession(session)
    var currentSession = session
    var model = opts.model ?: saved?.first ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
    var key = endpoint.first
    var baseUrl = endpoint.second
    val workDir = File(System.getProperty("user.dir"))
    var partial = AtomicReference("")

    val messages = ArrayList<AxlMessage>()
    messages.add(AxlMessage("system", SYSTEM_PROMPT))
    saved?.second?.let { messages.addAll(it) }

    RunState.onInterrupt = {
        val p = partial.get().trim()
        synchronized(messages) {
            if (p.isNotEmpty() && messages.lastOrNull()?.role == "user") {
                messages.add(AxlMessage("assistant", p))
            }
            saveSession(currentSession, model, messages)
        }
    }

    val banner = config.getProperty("banner")?.takeIf { it.isNotBlank() } ?: "$BRAND CLI $VERSION"
    val promptLabel = config.getProperty("prompt")?.takeIf { it.isNotBlank() } ?: "you"

    println(banner)
    println("Model: $model")
    if (providers.active() != null) {
        println("Provider: " + providers.active())
    }
    println("Session: $currentSession (${messages.size - 1} saved messages)")
    println("Type /help for commands, /exit to quit. Ctrl+C stops a reply.")
    val reader = System.`in`.bufferedReader()

    fun save() = saveSession(currentSession, model, messages)

    fun reloadSystemPrompt() {
        messages[0] = AxlMessage("system", buildSystemPrompt(workDir))
    }

    reloadSystemPrompt()

    while (true) {
        print("\n$promptLabel> ")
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
        if (text == "/new" || text.startsWith("/new ")) {
            val arg = text.removePrefix("/new").trim()
            while (messages.size > 1) {
                messages.removeAt(messages.size - 1)
            }
            partial.set("")
            if (arg.isNotEmpty()) {
                save()
                currentSession = arg.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { DEFAULT_SESSION }
                println("New chat in session $currentSession.")
            } else {
                println("New chat.")
            }
            save()
            continue
        }
        if (text == "/model" || text.startsWith("/model ")) {
            val arg = text.removePrefix("/model").trim()
            if (arg.isNotEmpty()) {
                model = arg
                saveConfig(null, model)
                save()
                println("Model set to $model")
            } else {
                println("Model: $model")
            }
            continue
        }
        if (text == "/models" || text.startsWith("/models ")) {
            handleModels(text.removePrefix("/models").trim()) { picked ->
                model = picked
                saveConfig(null, model)
                save()
                println("Model set to $model")
            }
            continue
        }
        if (text == "/skills" || text.startsWith("/skills ")) {
            handleSkills(text.removePrefix("/skills").trim())
            reloadSystemPrompt()
            continue
        }
        if (text == "/agents" || text.startsWith("/agents ")) {
            handleAgents(text.removePrefix("/agents").trim(), workDir)
            reloadSystemPrompt()
            continue
        }
        if (text == "/identity" || text.startsWith("/identity ")) {
            handleIdentity(text.removePrefix("/identity").trim())
            reloadSystemPrompt()
            continue
        }
        if (text == "/ui" || text.startsWith("/ui ")) {
            handleUi(text.removePrefix("/ui").trim())
            continue
        }
        if (text == "/provider" || text.startsWith("/provider ")) {
            val switched = handleProvider(text.removePrefix("/provider").trim(), providers, reader, key, baseUrl, model)
            if (switched != null) {
                // Apply the active provider to the live chat.
                key = switched.first
                baseUrl = switched.second
                val p = providers.active()?.let { providers.get(it) }
                if (p != null && p.model.isNotBlank()) {
                    model = p.model
                    saveConfig(null, model)
                }
                val ep = resolveEndpoint(opts, loadConfig(), providers)
                key = ep.first
                baseUrl = ep.second
                if (key.isEmpty()) {
                    println("Warning: no API key for this provider yet. Use /provider key <key>.")
                }
            }
            continue
        }
        if (text == "/sessions" || text.startsWith("/sessions ")) {
            val loaded = handleSessions(text.removePrefix("/sessions").trim(), currentSession, model, messages, reader)
            if (loaded != null) {
                save()
                currentSession = loaded.first
                model = loaded.second.ifEmpty { model }
                while (messages.size > 1) {
                    messages.removeAt(messages.size - 1)
                }
                messages.addAll(loadSession(currentSession)?.second ?: emptyList())
                reloadSystemPrompt()
                println("Session $currentSession loaded (${messages.size - 1} messages). Model: $model")
            }
            continue
        }
        if (text == "/boss" || text.startsWith("/boss ")) {
            val goal = text.removePrefix("/boss").trim()
            if (goal.isEmpty()) {
                println("Usage: /boss <goal>")
            } else {
                save()
                reloadSystemPrompt()
                val cfg = AgentConfig(key, model, baseUrl, workDir, opts.maxSteps)
                runBoss(cfg, goal, opts.maxTasks)
                RunState.interrupted = false
            }
            continue
        }
        if (text == "/harness" || text.startsWith("/harness ")) {
            val task = text.removePrefix("/harness").trim()
            if (task.isEmpty()) {
                println("Usage: /harness <task>")
            } else {
                val cfg = AgentConfig(key, model, baseUrl, workDir, opts.maxSteps)
                val outcome = AgentHarness(cfg).run(task)
                println()
                println(outcome.summary)
                RunState.interrupted = false
            }
            continue
        }
        if (text == "/magic" || text.startsWith("/magic ")) {
            println("/magic is not available. AXL does not override model refusals or access limits.")
            continue
        }
        if (text.startsWith("/")) {
            println("Unknown command. Type /help.")
            continue
        }
        if (key.isEmpty()) {
            println("No API key. Use /provider add <name> <url> to add a provider, or run: axl auth <api-key>")
            continue
        }

        reloadSystemPrompt()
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
            save()
        } else {
            println("Error: " + res.text)
            messages.removeAt(messages.size - 1)
        }
    }
    RunState.onInterrupt = null
    println("Bye.")
}

// /models lists model IDs. /models <n> or /models <id> picks one.
internal fun handleModels(arg: String, onPick: (String) -> Unit) {
    if (arg.isNotEmpty()) {
        // A number selects from the cached list; anything else is a model ID.
        val n = arg.toIntOrNull()
        if (n != null) {
            val cached = readModelsCache()
            if (n in 1..cached.size) {
                onPick(cached[n - 1])
            } else {
                println("No model at number $n. Run /models to see the list.")
            }
        } else {
            onPick(arg)
        }
        return
    }
    val key = stateKey()
    val baseUrl = stateBaseUrl()
    if (key.isEmpty()) {
        val cached = readModelsCache()
        if (cached.isEmpty()) {
            println("No API key and no cached model list. Use /provider add first.")
        } else {
            printModelList(cached)
        }
        return
    }
    val res = AxlClient(key, baseUrl).listModels()
    if (!res.ok) {
        println("Error: " + res.error)
    } else {
        saveModelsCache(res.models)
        printModelList(res.models)
        println("Pick one with: /models <number>")
    }
}

private fun printModelList(models: List<String>) {
    for ((idx, m) in models.withIndex()) {
        println((idx + 1).toString().padStart(3) + ". " + m)
    }
}

internal fun readModelsCache(): List<String> {
    val f = modelsCacheFile()
    if (!f.exists()) {
        return emptyList()
    }
    return f.readLines().map { it.trim() }.filter { it.isNotEmpty() }
}

internal fun handleSkills(arg: String) {
    if (arg.isEmpty() || arg == "list") {
        val skills = loadSkills()
        if (skills.isEmpty()) {
            println("No skills yet. Add one with: /skills add <name> <what the skill does>")
        } else {
            for ((name, text) in skills) {
                val short = text.replace("\n", " ").let { if (it.length > 80) it.take(80) + "..." else it }
                println("- $name: $short")
            }
            println("Skills are saved in " + skillsDir().path)
        }
        return
    }
    val parts = arg.split(Regex("\\s+"), limit = 2)
    when (parts[0]) {
        "add" -> {
            val rest = parts.getOrNull(1)?.trim().orEmpty()
            val sp = rest.split(Regex("\\s+"), limit = 2)
            val name = sp[0].lowercase().replace(Regex("[^a-z0-9._-]"), "-")
            val body = sp.getOrNull(1)?.trim().orEmpty()
            if (name.isEmpty() || body.isEmpty()) {
                println("Usage: /skills add <name> <what the skill does>")
            } else {
                val f = File(skillsDir(), "$name.md")
                f.parentFile?.mkdirs()
                f.writeText(body + "\n")
                restrict(f)
                println("Skill $name saved.")
            }
        }
        "remove", "rm", "delete" -> {
            val name = parts.getOrNull(1)?.trim()?.lowercase().orEmpty()
            val f = File(skillsDir(), "$name.md")
            if (name.isEmpty() || !f.exists()) {
                println("Skill not found: $name")
            } else {
                f.delete()
                println("Skill $name removed.")
            }
        }
        "show" -> {
            val name = parts.getOrNull(1)?.trim()?.lowercase().orEmpty()
            val f = File(skillsDir(), "$name.md")
            if (name.isEmpty() || !f.exists()) {
                println("Skill not found: $name")
            } else {
                println(f.readText().trim())
            }
        }
        else -> println("Usage: /skills [list|add <name> <text>|show <name>|remove <name>]")
    }
}

private fun loadSkills(): Map<String, String> {
    val dir = skillsDir()
    val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".md") } ?: return emptyMap()
    val result = LinkedHashMap<String, String>()
    for (f in files.sortedBy { it.name }) {
        result[f.name.removeSuffix(".md")] = f.readText().trim()
    }
    return result
}

// AGENTS.md in the working directory. /agents shows it, /agents add appends, /agents clear empties it.
internal fun handleAgents(arg: String, workDir: File) {
    val f = File(workDir, "AGENTS.md")
    when {
        arg.isEmpty() || arg == "show" -> {
            println("File: " + f.path)
            if (f.exists() && f.readText().isNotBlank()) {
                println(f.readText().trim())
            } else {
                println("(no AGENTS.md yet)")
                println("Add rules with: /agents add <rule>")
            }
        }
        arg.startsWith("add ") -> {
            val body = arg.removePrefix("add ").trim()
            if (body.isEmpty()) {
                println("Usage: /agents add <rule>")
            } else {
                val old = if (f.exists()) f.readText().trimEnd() else ""
                f.writeText((if (old.isEmpty()) "" else old + "\n") + "- " + body + "\n")
                println("AGENTS.md updated for this folder.")
            }
        }
        arg == "clear" -> {
            if (f.exists()) {
                f.delete()
            }
            println("AGENTS.md cleared for this folder.")
        }
        else -> println("Usage: /agents [show|add <rule>|clear]   (AGENTS.md in the current folder)")
    }
}

// Identity is the assistant persona, stored in ~/.config/axl/identity.md.
internal fun handleIdentity(arg: String) {
    val f = identityFile()
    when {
        arg.isEmpty() || arg == "show" -> {
            println("File: " + f.path)
            if (f.exists() && f.readText().isNotBlank()) {
                println(f.readText().trim())
            } else {
                println("(no identity yet)")
                println("Set it with: /identity set <text>")
            }
        }
        arg.startsWith("set ") -> {
            val body = arg.removePrefix("set ").trim()
            if (body.isEmpty()) {
                println("Usage: /identity set <text>")
            } else {
                f.parentFile?.mkdirs()
                f.writeText(body + "\n")
                restrict(f)
                println("Identity saved.")
            }
        }
        arg.startsWith("add ") -> {
            val body = arg.removePrefix("add ").trim()
            if (body.isEmpty()) {
                println("Usage: /identity add <text>")
            } else {
                val old = if (f.exists()) f.readText().trimEnd() else ""
                f.parentFile?.mkdirs()
                f.writeText((if (old.isEmpty()) "" else old + "\n") + body + "\n")
                restrict(f)
                println("Identity updated.")
            }
        }
        arg == "clear" -> {
            if (f.exists()) {
                f.delete()
            }
            println("Identity cleared.")
        }
        else -> println("Usage: /identity [show|set <text>|add <text>|clear]")
    }
}

// UI settings for the terminal: banner and prompt label, stored in the config file.
internal fun handleUi(arg: String) {
    val p = loadConfig()
    when {
        arg.isEmpty() || arg == "show" -> {
            println("Banner: " + (p.getProperty("banner") ?: "$BRAND CLI $VERSION"))
            println("Prompt: " + (p.getProperty("prompt") ?: "you") + ">")
            println("Usage: /ui banner <text> | /ui prompt <text> | /ui reset")
        }
        arg.startsWith("banner ") -> {
            val v = arg.removePrefix("banner ").trim()
            p.setProperty("banner", v)
            storeConfig(p)
            println("Banner set. It shows on the next start.")
        }
        arg.startsWith("prompt ") -> {
            val v = arg.removePrefix("prompt ").trim().ifEmpty { "you" }
            p.setProperty("prompt", v)
            storeConfig(p)
            println("Prompt label set. It shows on the next start.")
        }
        arg == "reset" -> {
            p.remove("banner")
            p.remove("prompt")
            storeConfig(p)
            println("UI settings reset.")
        }
        else -> println("Usage: /ui [show|banner <text>|prompt <text>|reset]")
    }
}

// Provider commands. Returns the new (key, baseUrl) when a provider switch happens.
internal fun handleProvider(
    arg: String,
    store: ProviderStore,
    reader: java.io.BufferedReader,
    currentKey: String,
    currentBaseUrl: String,
    currentModel: String
): Pair<String, String>? {
    if (arg.isEmpty() || arg == "list") {
        val names = store.names()
        if (names.isEmpty()) {
            println("No providers yet.")
            println("Add one with: /provider add <name> <base-url>")
            println("Example: /provider add nvidia https://integrate.api.nvidia.com/v1")
        } else {
            for (n in names) {
                val p = store.get(n) ?: continue
                val mark = if (n == store.active()) " *" else ""
                val keyState = if (p.key.isNotBlank()) "key set" else "no key"
                println("- $n$mark  " + p.url + "  (" + keyState + (if (p.model.isNotBlank()) ", model " + p.model else "") + ")")
            }
            println("Active: " + (store.active() ?: "none (using config)"))
        }
        return null
    }
    val parts = arg.split(Regex("\\s+"), limit = 3)
    when (parts[0]) {
        "add" -> {
            val name = parts.getOrNull(1)?.trim()?.lowercase()?.replace(Regex("[^a-z0-9._-]"), "-").orEmpty()
            val url = parts.getOrNull(2)?.trim()?.removeSuffix("/").orEmpty()
            if (name.isEmpty() || url.isEmpty() || !url.startsWith("http")) {
                println("Usage: /provider add <name> <base-url>")
                return null
            }
            if (store.get(name) != null) {
                println("Provider $name exists. Use /provider key $name to change the key, or /provider remove $name.")
                return null
            }
            print("API key for $name (hidden, empty to skip): ")
            System.out.flush()
            val key = readSecret(reader).trim()
            store.add(name, url, key, "")
            store.use(name)
            println("Provider $name added and set active.")
            return if (key.isNotEmpty()) key to url else currentKey to currentBaseUrl
        }
        "use", "select" -> {
            val name = parts.getOrNull(1)?.trim()?.lowercase().orEmpty()
            val p = store.get(name)
            if (p == null) {
                println("Provider not found: $name")
                return null
            }
            store.use(name)
            if (p.model.isNotBlank()) {
                saveConfig(null, p.model)
            }
            println("Provider $name is active (" + p.url + ").")
            println("Model: " + p.model.ifBlank { currentModel })
            if (p.key.isBlank()) {
                println("No API key yet. Use /provider key $name <key>.")
            }
            return p.key to p.url
        }
        "key" -> {
            val name = parts.getOrNull(1)?.trim()?.lowercase().orEmpty()
            val p = store.get(name)
            if (p == null) {
                println("Provider not found: $name")
                return null
            }
            val rest = parts.getOrNull(2)?.trim().orEmpty()
            val key = if (rest.isNotEmpty()) {
                rest
            } else {
                print("API key for $name (hidden): ")
                System.out.flush()
                readSecret(reader).trim()
            }
            if (key.isEmpty()) {
                println("No key given.")
                return null
            }
            store.add(name, p.url, key, p.model)
            println("Key saved for $name.")
            if (name == store.active()) {
                return key to p.url
            }
            return null
        }
        "model" -> {
            val name = parts.getOrNull(1)?.trim()?.lowercase().orEmpty()
            val p = store.get(name)
            if (p == null) {
                println("Provider not found: $name")
                return null
            }
            val model = parts.getOrNull(2)?.trim().orEmpty()
            if (model.isEmpty()) {
                println("Model: " + p.model.ifBlank { "(not set)" })
            } else {
                store.add(name, p.url, p.key, model)
                println("Model for $name set to $model.")
                if (name == store.active()) {
                    saveConfig(null, model)
                }
            }
            return null
        }
        "models" -> {
            val p = store.active()?.let { store.get(it) }
            val k = p?.key?.ifBlank { null } ?: currentKey
            val u = p?.url?.ifBlank { null } ?: currentBaseUrl
            if (k.isEmpty()) {
                println("No API key for this provider.")
                return null
            }
            val res = AxlClient(k, u).listModels()
            if (!res.ok) {
                println("Error: " + res.error)
            } else {
                saveModelsCache(res.models)
                printModelList(res.models)
                println("Pick one with: /models <number> or /provider model <name> <id>")
            }
            return null
        }
        "remove", "rm", "delete" -> {
            val name = parts.getOrNull(1)?.trim()?.lowercase().orEmpty()
            if (store.get(name) == null) {
                println("Provider not found: $name")
                return null
            }
            store.remove(name)
            println("Provider $name removed.")
            val ep = resolveEndpoint(Options(), loadConfig(), store)
            return ep.first to ep.second
        }
        else -> {
            println("Usage: /provider [list|add <name> <url>|use <name>|key <name>|model <name> <id>|models|remove <name>]")
            return null
        }
    }
}

// Reads a secret without showing it when a real terminal is attached.
private fun readSecret(reader: java.io.BufferedReader): String {
    val console = System.console()
    if (console != null) {
        return try {
            String(console.readPassword() ?: CharArray(0))
        } catch (_: Exception) {
            reader.readLine() ?: ""
        }
    }
    return reader.readLine() ?: ""
}

// Sessions: list, load, save and delete chat files in ~/.config/axl/sessions.
internal fun handleSessions(
    arg: String,
    currentSession: String,
    currentModel: String,
    messages: List<AxlMessage>,
    reader: java.io.BufferedReader
): Pair<String, String>? {
    val trimmed = arg.trim()
    if (trimmed.isEmpty() || trimmed == "list") {
        val names = sessionNames()
        if (names.isEmpty()) {
            println("No saved sessions.")
            return null
        }
        for (n in names) {
            val loaded = loadSession(n)
            val count = loaded?.second?.size ?: 0
            val model = loaded?.first ?: ""
            val mark = if (n == currentSession) " *" else ""
            val first = loaded?.second?.firstOrNull { it.role == "user" }?.content?.replace("\n", " ")?.take(40) ?: ""
            println("- $n$mark  ($count messages" + (if (model.isNotEmpty()) ", $model" else "") + ")" + (if (first.isNotEmpty()) "  \"" + first + "\"" else ""))
        }
        println("Load one with: /sessions load <name>")
        return null
    }
    val parts = trimmed.split(Regex("\\s+"), limit = 2)
    val arg1 = parts.getOrNull(1)?.trim().orEmpty()
    when (parts[0]) {
        "load", "open", "resume" -> {
            if (arg1.isEmpty()) {
                println("Usage: /sessions load <name>")
                return null
            }
            val safe = arg1.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val loaded = loadSession(safe)
            if (loaded == null) {
                println("Session not found: $safe")
                return null
            }
            return safe to (loaded.first ?: currentModel)
        }
        "save", "copy" -> {
            if (arg1.isEmpty()) {
                println("Usage: /sessions save <name>")
                return null
            }
            val safe = arg1.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { DEFAULT_SESSION }
            saveSession(safe, currentModel, messages)
            println("Saved current chat as session $safe.")
            return null
        }
        "delete", "rm" -> {
            if (arg1.isEmpty()) {
                println("Usage: /sessions delete <name>")
                return null
            }
            val safe = arg1.replace(Regex("[^A-Za-z0-9._-]"), "_")
            if (safe == currentSession) {
                println("Cannot delete the session in use. Switch first with /sessions load <name> or /new <name>.")
                return null
            }
            val f = sessionFile(safe)
            if (!f.exists()) {
                println("Session not found: $safe")
            } else {
                f.delete()
                println("Session $safe deleted.")
            }
            return null
        }
        else -> println("Usage: /sessions [list|load <name>|save <name>|delete <name>]")
    }
    return null
}

internal fun sessionNames(): List<String> {
    val dir = File(configDir(), "sessions")
    return dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
        ?.map { it.name.removeSuffix(".json") }
        ?.sorted()
        ?: emptyList()
}

// Builds the system prompt from the base prompt, identity, AGENTS.md and skills.
internal fun buildSystemPrompt(workDir: File): String {
    val sb = StringBuilder(SYSTEM_PROMPT)
    val identity = identityFile().takeIf { it.exists() }?.readText()?.trim().orEmpty()
    if (identity.isNotEmpty()) {
        sb.append("\n\nIdentity:\n").append(identity)
    }
    val agents = File(workDir, "AGENTS.md").takeIf { it.exists() }?.readText()?.trim().orEmpty()
    if (agents.isNotEmpty()) {
        sb.append("\n\nProject instructions (AGENTS.md):\n").append(agents)
    }
    val skills = loadSkills()
    if (skills.isNotEmpty()) {
        sb.append("\n\nSkills:")
        for ((name, body) in skills) {
            sb.append("\n- ").append(name).append(": ").append(body.replace("\n", " "))
        }
    }
    return sb.toString()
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

// Named OpenAI-compatible providers, saved in ~/.config/axl/providers.properties.
internal class ProviderStore {
    private val file = File(configDir(), "providers.properties")
    private val props = Properties()

    init {
        if (file.exists()) {
            try {
                file.inputStream().use { props.load(it) }
            } catch (_: Exception) {
            }
        }
    }

    fun names(): List<String> =
        props.stringPropertyNames()
            .filter { it.startsWith("name.") && it.endsWith(".url") }
            .map { it.removePrefix("name.").removeSuffix(".url") }
            .sorted()

    fun active(): String? = props.getProperty("active")?.trim()?.takeIf { it.isNotEmpty() }

    fun get(name: String): Provider? {
        if (!names().contains(name)) {
            return null
        }
        val url = props.getProperty("name.$name.url").orEmpty()
        val key = props.getProperty("name.$name.key").orEmpty()
        val model = props.getProperty("name.$name.model").orEmpty()
        return Provider(name, url, key, model)
    }

    fun add(name: String, url: String, key: String, model: String) {
        props.setProperty("name.$name.url", url)
        props.setProperty("name.$name.key", key)
        props.setProperty("name.$name.model", model)
        save()
    }

    fun use(name: String) {
        props.setProperty("active", name)
        save()
    }

    fun remove(name: String) {
        props.remove("name.$name.url")
        props.remove("name.$name.key")
        props.remove("name.$name.model")
        if (active() == name) {
            props.remove("active")
        }
        save()
    }

    private fun save() {
        try {
            file.parentFile?.mkdirs()
            file.outputStream().use { props.store(it, "AXL providers") }
            restrict(file)
        } catch (e: Exception) {
            println("Could not save providers: " + e.message)
        }
    }
}

internal data class Provider(val name: String, val url: String, val key: String, val model: String)

// Returns (key, baseUrl): flags, env, active provider, then config file.
internal fun resolveEndpoint(opts: Options, config: Properties, providers: ProviderStore): Pair<String, String> {
    val p = providers.active()?.let { providers.get(it) }
    val key = opts.key
        ?: System.getenv("NVIDIA_API_KEY")
        ?: p?.key?.takeIf { it.isNotBlank() }
        ?: config.getProperty("api_key")
        ?: ""
    val baseUrl = opts.baseUrl
        ?: p?.url?.takeIf { it.isNotBlank() }
        ?: config.getProperty("base_url")?.takeIf { it.isNotBlank() }
        ?: AxlClient.BASE_URL
    return key to baseUrl
}

internal fun stateKey(): String {
    val providers = ProviderStore()
    val p = providers.active()?.let { providers.get(it) }
    return p?.key?.takeIf { it.isNotBlank() }
        ?: System.getenv("NVIDIA_API_KEY")
        ?: loadConfig().getProperty("api_key")
        ?: ""
}

internal fun stateBaseUrl(): String {
    val providers = ProviderStore()
    val p = providers.active()?.let { providers.get(it) }
    return p?.url?.takeIf { it.isNotBlank() }
        ?: loadConfig().getProperty("base_url")?.takeIf { it.isNotBlank() }
        ?: AxlClient.BASE_URL
}

internal fun configDir(): File = File(System.getProperty("user.home"), ".config/axl")

internal fun configFile(): File = File(configDir(), "config.properties")

internal fun skillsDir(): File = File(configDir(), "skills")

internal fun identityFile(): File = File(configDir(), "identity.md")

internal fun modelsCacheFile(): File = File(configDir(), "models.txt")

// Saves the model IDs so that shell completion works without a network call.
internal fun saveModelsCache(models: List<String>) {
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

internal fun sessionFile(name: String): File {
    val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { DEFAULT_SESSION }
    return File(configDir(), "sessions/$safe.json")
}

internal fun loadSession(name: String): Pair<String?, List<AxlMessage>>? {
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

internal fun saveSession(name: String, model: String, messages: List<AxlMessage>) {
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

internal fun restrict(f: File) {
    // Only the owner can read or write the file.
    f.setReadable(false, false)
    f.setReadable(true, true)
    f.setWritable(false, false)
    f.setWritable(true, true)
}

internal fun loadConfig(): Properties {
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

internal fun storeConfig(p: Properties) {
    val f = configFile()
    try {
        f.parentFile?.mkdirs()
        f.outputStream().use { p.store(it, "AXL config") }
        restrict(f)
    } catch (e: Exception) {
        println("Could not save config: " + e.message)
    }
}

internal fun saveConfig(key: String?, model: String) {
    val p = loadConfig()
    if (key != null) {
        p.setProperty("api_key", key)
    }
    p.setProperty("model", model)
    storeConfig(p)
}

private fun missingKey() {
    println("No API key. Set it with: axl auth <api-key>")
    println("Or set the NVIDIA_API_KEY environment variable.")
    println("Or add a provider in chat: /provider add <name> <base-url>")
    exitProcess(1)
}

private fun printHelp() {
    println(
        """
        $BRAND CLI $VERSION - chat with NVIDIA models from the terminal.

        Usage:
          axl [chat]                Start the full-screen chat UI (use --plain for line mode)
          echo "prompt" | axl       Send a piped prompt and print the reply
          axl run "prompt"          Send one prompt and print the reply
          axl models                List model IDs from the active provider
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
          --plain                   Use the simple line prompt (no full-screen UI)

        The key is read from --key, then NVIDIA_API_KEY, then the active provider,
        then the config file.
        Chat sessions are saved in ~/.config/axl/sessions and resume on the next start.
        Press Ctrl+C during a reply to stop it. The partial reply stays in the session.
        """.trimIndent()
    )
}

internal fun printChatHelp() {
    println(
        """
        Chat commands:
          /model [id]        Show the model, or switch to another model
          /models [n|id]     List models, or pick one by number or ID
          /new [name]        Start a new chat (optionally in a new session)
          /sessions [list]   List saved chats
          /sessions load <name> | save <name> | delete <name>
          /boss <goal>       Boss plans tasks and runs one agent per task
          /harness <task>    Run one agent with tools in this folder
          /skills            List skills  (/skills add <name> <text>, show, remove)
          /agents            Show or edit AGENTS.md in this folder (add <rule>, clear)
          /identity          Show or set the assistant identity (set/add/clear <text>)
          /provider          List providers (/provider add <name> <url>, use, key, model, models, remove)
          /ui                Show or change the banner and prompt (banner/prompt/reset)
          /help              Show this help
          /exit              Quit

        Ctrl+C stops the reply in progress. Press Ctrl+C at the prompt to quit.
        """.trimIndent()
    )
}
