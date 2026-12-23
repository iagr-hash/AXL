package com.axl.cli

import com.axl.sdk.AxlClient
import com.axl.sdk.AxlMessage
import com.axl.sdk.AxlResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.PrintStream
import java.util.Properties
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

private const val CSI = "\u001b["
private const val RESET = "\u001b[0m"
private const val SPINNER = "⠋⠙⠹⠸⠼⠴⠦⠧⠇⠏"

private sealed class Key {
    data class Ch(val c: Char) : Key()
    object Enter : Key()
    object Backspace : Key()
    object Delete : Key()
    object Left : Key()
    object Right : Key()
    object Up : Key()
    object Down : Key()
    object Home : Key()
    object End : Key()
    object PgUp : Key()
    object PgDn : Key()
    object Tab : Key()
    object Esc : Key()
    object CtrlC : Key()
    object CtrlD : Key()
    object CtrlL : Key()
    object CtrlU : Key()
    object CtrlW : Key()
    object CtrlA : Key()
    object CtrlE : Key()
    object Eof : Key()
    object Unknown : Key()
}

private data class Entry(val role: String, val content: String)

private data class Item(val label: String, val value: String)

private class Overlay(val title: String, val items: List<Item>, val hint: String) {
    val query = StringBuilder()
    var selected = 0

    fun filtered(): List<Item> {
        val q = query.toString().trim()
        if (q.isEmpty()) {
            return items
        }
        return items.filter { it.label.contains(q, ignoreCase = true) }
    }
}

private class PendingPrompt(val label: String, val mask: Boolean, val onDone: (String) -> Unit)

private data class VLine(val ansi: String, val width: Int)

// Controls the terminal: alternate screen, raw key input, and the stty restore.
private class RawTerminal(private val out: PrintStream) {
    private var saved = ""
    private var active = false
    private var sizeAt = 0L
    private var sizeCache = Pair(80, 24)

    fun start(): Boolean {
        if (active) {
            return true
        }
        return try {
            saved = runStty("-g").trim()
            if (saved.isEmpty()) {
                return false
            }
            runStty("-echo -icanon -isig min 1 time 0")
            out.print(CSI + "?1049h" + CSI + "?25l" + CSI + "2J" + CSI + "H")
            out.flush()
            active = true
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stop() {
        if (!active) {
            return
        }
        active = false
        try {
            out.print(RESET + CSI + "?25h" + CSI + "?1049l")
            out.flush()
            runStty(saved)
        } catch (_: Exception) {
        }
    }

    fun size(): Pair<Int, Int> {
        val now = System.currentTimeMillis()
        if (now - sizeAt < 400) {
            return sizeCache
        }
        sizeAt = now
        try {
            val parts = runStty("size").trim().split(Regex("\\s+"))
            if (parts.size == 2) {
                val rows = parts[0].toIntOrNull()
                val cols = parts[1].toIntOrNull()
                if (rows != null && cols != null && rows > 0 && cols > 0) {
                    sizeCache = Pair(cols, rows)
                }
            }
        } catch (_: Exception) {
        }
        return sizeCache
    }

    private fun runStty(args: String): String {
        val p = ProcessBuilder("/bin/sh", "-c", "stty $args < /dev/tty 2>/dev/null").start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return text
    }
}

private val COMMANDS = listOf(
    "/help" to "Show help",
    "/model" to "Show the model, or switch: /model <id>",
    "/models" to "Pick a model from the provider list",
    "/new" to "Start a new chat: /new [name]",
    "/clear" to "Clear the chat pane",
    "/sessions" to "List, load, save or delete chats",
    "/provider" to "Providers: add, use, key, model, remove",
    "/auth" to "Save the NVIDIA API key: /auth <key>",
    "/skills" to "Skills: list, add, show, remove",
    "/agents" to "Show or edit AGENTS.md: add <rule>, clear",
    "/identity" to "Show or set the assistant identity",
    "/ui" to "Banner and prompt settings",
    "/harness" to "Run one agent with tools: /harness <task>",
    "/boss" to "Plan and run tasks: /boss <goal>",
    "/exit" to "Quit",
)

private val HELP_TEXT = """
    AXL AGL full-screen chat

    Type a message and press Enter. The reply streams into the chat pane.

    Keys:
      Enter              Send the message or run the command
      Tab                Complete the selected command
      Up / Down          Move in the command menu or input history
      PgUp / PgDn        Scroll the chat
      Esc                Stop the reply, or close the list
      Ctrl+C             Stop the reply. At an empty prompt: press twice to quit
      Ctrl+L             Redraw the screen
      Ctrl+U / Ctrl+W    Clear the line / delete the last word

    Commands:
      /help              Show this help
      /model [id]        Show the model, or switch to another model
      /models            Pick a model from the provider list
      /new [name]        Start a new chat (optionally in a new session)
      /clear             Clear the chat pane
      /sessions          Pick a saved chat. Also: /sessions save <name>, /sessions delete <name>
      /provider          List providers. Also: /provider add <name> <url>, use <name>, key <name> <key>, model <name> <id>, remove <name>
      /auth <key>        Save the NVIDIA API key on this machine
      /skills            List skills  (/skills add <name> <text>, show, remove)
      /agents            Show or edit AGENTS.md in this folder (add <rule>, clear)
      /identity          Show or set the assistant identity (set/add/clear <text>)
      /ui                Show or change the banner and prompt (banner/prompt/reset)
      /harness <task>    Run one agent with tools in this folder
      /boss <goal>       Boss plans tasks and runs one agent per task
      /exit              Quit
""".trimIndent()

/**
 * Full-screen terminal UI for the AXL chat: header bar, scrolling chat pane,
 * input box, status line, slash-command menu and list pickers.
 */
internal class TuiChat(
    private val opts: Options,
    config: Properties,
    private val providers: ProviderStore,
    endpoint: Pair<String, String>
) {
    private val out: PrintStream = System.out
    private val lock = Any()
    private val queue = LinkedBlockingQueue<Key>()
    private val term = RawTerminal(out)
    private val workDir = File(System.getProperty("user.dir"))

    private var key: String = endpoint.first
    private var baseUrl: String = endpoint.second
    private var currentSession: String
    private var model: String

    private val transcript = ArrayList<Entry>()
    private var streaming = false
    private var streamText = ""
    private var activeClient: AxlClient? = null

    private val input = StringBuilder()
    private var cursor = 0
    private val history = ArrayList<String>()
    private var histIdx = -1
    private var draft = ""
    private var menuSel = 0

    private var scrollBack = 0
    private var overlay: Overlay? = null
    private var prompt: PendingPrompt? = null
    private var busy: String? = null
    private var dirty = true
    private var quit = false
    private var lastCtrlC = 0L
    private var spinnerFrame = 0

    init {
        val session = opts.session?.trim()?.ifEmpty { null } ?: DEFAULT_SESSION
        val saved = loadSession(session)
        currentSession = session
        model = opts.model ?: saved?.first ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
        saved?.second?.forEach { m ->
            if (m.role == "user" || m.role == "assistant") {
                transcript.add(Entry(m.role, m.content))
            }
        }
        loadHistory()
    }

    fun run() {
        if (!term.start()) {
            startPlainChat(opts, loadConfig(), providers, key to baseUrl)
            return
        }
        val hook = Thread { term.stop() }
        try {
            Runtime.getRuntime().addShutdownHook(hook)
        } catch (_: Exception) {
        }
        try {
            Thread { readKeys(System.`in`, queue) }.apply {
                isDaemon = true
                name = "axl-keys"
                start()
            }
            loop()
        } finally {
            term.stop()
            try {
                Runtime.getRuntime().removeShutdownHook(hook)
            } catch (_: Exception) {
            }
        }
        out.println("Bye.")
    }

    private fun loop() {
        var lastFrame = 0L
        while (true) {
            val k = queue.poll(40, TimeUnit.MILLISECONDS)
            if (k != null) {
                synchronized(lock) { handleKey(k) }
            }
            val now = System.currentTimeMillis()
            val streamingNow = synchronized(lock) { streaming || busy != null }
            if (streamingNow && now - lastFrame > 100) {
                lastFrame = now
                synchronized(lock) { spinnerFrame++; dirty = true }
            }
            if (synchronized(lock) { dirty }) {
                synchronized(lock) { render() }
            }
            if (synchronized(lock) { quit }) {
                break
            }
        }
    }

    // ---------- key handling ----------

    private fun handleKey(k: Key) {
        if (k is Key.Eof) {
            quit = true
            return
        }
        if (k is Key.CtrlL) {
            dirty = true
            return
        }
        val ov = overlay
        if (ov != null) {
            handleOverlayKey(ov, k)
            return
        }
        val pr = prompt
        if (pr != null) {
            handlePromptKey(pr, k)
            return
        }
        when (k) {
            is Key.Ch -> {
                if (!k.c.isISOControl()) {
                    input.insert(cursor, k.c)
                    cursor++
                }
            }
            Key.Backspace -> if (cursor > 0) {
                input.deleteCharAt(cursor - 1)
                cursor--
            }
            Key.Delete -> if (cursor < input.length) {
                input.deleteCharAt(cursor)
            }
            Key.Left -> if (cursor > 0) cursor--
            Key.Right -> if (cursor < input.length) cursor++
            Key.Home, Key.CtrlA -> cursor = 0
            Key.End, Key.CtrlE -> cursor = input.length
            Key.CtrlU -> {
                input.setLength(0)
                cursor = 0
            }
            Key.CtrlW -> {
                val end = cursor
                while (cursor > 0 && input[cursor - 1] == ' ') cursor--
                while (cursor > 0 && input[cursor - 1] != ' ') cursor--
                input.delete(cursor, end)
            }
            Key.Up -> {
                val menu = menuItems()
                if (menu.isNotEmpty()) {
                    menuSel = (menuSel - 1 + menu.size) % menu.size
                } else {
                    historyPrev()
                }
            }
            Key.Down -> {
                val menu = menuItems()
                if (menu.isNotEmpty()) {
                    menuSel = (menuSel + 1) % menu.size
                } else {
                    historyNext()
                }
            }
            Key.Tab -> {
                val menu = menuItems()
                if (menu.isNotEmpty()) {
                    val pick = menu[menuSel.coerceIn(0, menu.size - 1)].first
                    input.setLength(0)
                    input.append(pick).append(' ')
                    cursor = input.length
                }
            }
            Key.PgUp -> scrollBack += (term.size().second - 4).coerceAtLeast(1)
            Key.PgDn -> scrollBack = (scrollBack - (term.size().second - 4).coerceAtLeast(1)).coerceAtLeast(0)
            Key.Esc -> {
                if (streaming) {
                    cancelReply()
                }
            }
            Key.CtrlC -> {
                if (streaming) {
                    cancelReply()
                } else if (input.isNotEmpty()) {
                    input.setLength(0)
                    cursor = 0
                } else {
                    val now = System.currentTimeMillis()
                    if (now - lastCtrlC < 1500) {
                        quit = true
                    } else {
                        lastCtrlC = now
                        addNotice("Press Ctrl+C again to quit.")
                    }
                }
            }
            Key.CtrlD -> quit = true
            Key.Enter -> submit()
            else -> {}
        }
        dirty = true
    }

    private fun cancelReply() {
        activeClient?.cancel()
        busy = null
    }

    private fun handlePromptKey(pr: PendingPrompt, k: Key) {
        when (k) {
            is Key.Ch -> if (!k.c.isISOControl()) input.append(k.c)
            Key.Backspace -> if (input.isNotEmpty()) input.setLength(input.length - 1)
            Key.CtrlU -> input.setLength(0)
            Key.Enter -> {
                val value = input.toString().trim()
                input.setLength(0)
                cursor = 0
                prompt = null
                pr.onDone(value)
            }
            Key.Esc, Key.CtrlC -> {
                input.setLength(0)
                cursor = 0
                prompt = null
                addNotice("Cancelled.")
            }
            else -> {}
        }
        dirty = true
    }

    private fun handleOverlayKey(ov: Overlay, k: Key) {
        val items = ov.filtered()
        when (k) {
            is Key.Ch -> if (!k.c.isISOControl()) {
                ov.query.append(k.c)
                ov.selected = 0
            }
            Key.Backspace -> if (ov.query.isNotEmpty()) {
                ov.query.setLength(ov.query.length - 1)
                ov.selected = 0
            }
            Key.CtrlU -> {
                ov.query.setLength(0)
                ov.selected = 0
            }
            Key.Up -> if (items.isNotEmpty()) ov.selected = (ov.selected - 1 + items.size) % items.size
            Key.Down -> if (items.isNotEmpty()) ov.selected = (ov.selected + 1) % items.size
            Key.Enter -> {
                val pick = items.getOrNull(ov.selected.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
                overlay = null
                if (pick != null) {
                    onOverlayPick(ov, pick)
                }
            }
            Key.Esc, Key.CtrlC -> overlay = null
            else -> {}
        }
        dirty = true
    }

    private fun onOverlayPick(ov: Overlay, pick: Item) {
        if (ov.title.startsWith("Models")) {
            model = pick.value
            saveConfig(null, model)
            saveCurrent()
            addNotice("Model set to $model")
        } else if (ov.title.startsWith("Sessions")) {
            loadSessionByName(pick.value)
        }
    }

    private fun menuItems(): List<Pair<String, String>> {
        val t = input.toString()
        if (overlay != null || prompt != null || !t.startsWith("/") || t.contains(' ')) {
            return emptyList()
        }
        return COMMANDS.filter { it.first.startsWith(t.lowercase()) }
    }

    private fun historyPrev() {
        if (history.isEmpty()) {
            return
        }
        if (histIdx == -1) {
            draft = input.toString()
            histIdx = history.size - 1
        } else if (histIdx > 0) {
            histIdx--
        }
        setInput(history[histIdx])
    }

    private fun historyNext() {
        if (histIdx == -1) {
            return
        }
        if (histIdx < history.size - 1) {
            histIdx++
            setInput(history[histIdx])
        } else {
            histIdx = -1
            setInput(draft)
            draft = ""
        }
    }

    private fun setInput(value: String) {
        input.setLength(0)
        input.append(value)
        cursor = input.length
    }

    private fun submit() {
        if (input.isEmpty() || input.toString().isBlank()) {
            return
        }
        val text = input.toString().trim()
        setInput("")
        histIdx = -1
        draft = ""
        addHistory(text)
        val lower = text.lowercase()
        when (lower) {
            "help" -> runCommand("/help")
            "exit", "quit" -> quit = true
            else -> if (text.startsWith("/")) runCommand(text) else sendMessage(text)
        }
        dirty = true
    }

    // ---------- chat ----------

    private fun sendMessage(text: String) {
        if (key.isEmpty()) {
            addNotice("No API key. Use /auth <key>, or /provider add <name> <url>, or run: axl auth <api-key>")
            return
        }
        if (streaming) {
            addNotice("Wait for the current reply, or press Esc to stop it.")
            return
        }
        val userEntry = Entry("user", text)
        transcript.add(userEntry)
        scrollBack = 0
        streaming = true
        streamText = ""
        val msgs = apiMessages()
        val client = AxlClient(key, baseUrl)
        activeClient = client
        RunState.activeClient.set(client)
        dirty = true
        Thread {
            val res: AxlResult = try {
                client.chat(model, msgs, onDelta = { full ->
                    synchronized(lock) {
                        streamText = full
                        dirty = true
                    }
                })
            } catch (e: Exception) {
                AxlResult(false, e.message ?: "Error")
            }
            synchronized(lock) {
                streaming = false
                activeClient = null
                RunState.activeClient.set(null)
                if (res.cancelled) {
                    if (streamText.isNotBlank()) {
                        transcript.add(Entry("assistant", streamText.trim()))
                        trimTranscript()
                        saveCurrent()
                    }
                    addNotice("Reply stopped.")
                } else if (res.ok) {
                    transcript.add(Entry("assistant", res.text.trim()))
                    trimTranscript()
                    saveCurrent()
                } else {
                    val at = transcript.indexOfLast { it === userEntry }
                    if (at >= 0) {
                        transcript.removeAt(at)
                    }
                    if (input.isEmpty()) {
                        setInput(text)
                    }
                    addError(res.text)
                }
                streamText = ""
                dirty = true
            }
        }.apply {
            isDaemon = true
            name = "axl-chat"
            start()
        }
    }

    private fun apiMessages(): List<AxlMessage> {
        val list = ArrayList<AxlMessage>()
        list.add(AxlMessage("system", buildSystemPrompt(workDir)))
        for (e in transcript) {
            if (e.role == "user" || e.role == "assistant") {
                list.add(AxlMessage(e.role, e.content))
            }
        }
        return list
    }

    private fun trimTranscript() {
        while (transcript.count { it.role == "user" || it.role == "assistant" } > MAX_MESSAGES) {
            val idx = transcript.indexOfFirst { it.role == "user" || it.role == "assistant" }
            if (idx < 0) {
                break
            }
            transcript.removeAt(idx)
        }
    }

    private fun saveCurrent() {
        saveSession(currentSession, model, apiMessages())
    }

    private fun addNotice(text: String) {
        if (text.isNotBlank()) {
            for (line in text.trimEnd().split("\n")) {
                transcript.add(Entry("notice", line))
            }
            dirty = true
        }
    }

    private fun addError(text: String) {
        transcript.add(Entry("error", text.ifBlank { "Error" }))
        dirty = true
    }

    // ---------- commands ----------

    private fun runCommand(line: String) {
        val space = line.indexOf(' ')
        val cmd = (if (space < 0) line else line.substring(0, space)).lowercase()
        val arg = if (space < 0) "" else line.substring(space + 1).trim()
        when (cmd) {
            "/exit", "/quit" -> quit = true
            "/help", "/?" -> addNotice(HELP_TEXT)
            "/clear" -> {
                transcript.clear()
                scrollBack = 0
                addNotice("Chat pane cleared.")
            }
            "/new" -> {
                saveCurrent()
                transcript.clear()
                scrollBack = 0
                if (arg.isNotEmpty()) {
                    currentSession = sanitizeSession(arg)
                }
                saveCurrent()
                addNotice("New chat in session $currentSession.")
            }
            "/model" -> {
                if (arg.isEmpty()) {
                    addNotice("Model: $model")
                } else {
                    model = arg
                    saveConfig(null, model)
                    saveCurrent()
                    addNotice("Model set to $model")
                }
            }
            "/models" -> openModelsOverlay()
            "/sessions" -> handleSessionsCmd(arg)
            "/provider" -> handleProviderCmd(arg)
            "/auth" -> {
                if (arg.isEmpty()) {
                    addNotice("Usage: /auth <api-key>")
                } else {
                    saveConfig(arg, model)
                    key = arg
                    addNotice("Key saved to " + configFile().path)
                }
            }
            "/skills" -> addNotice(captureOut { handleSkills(arg) })
            "/agents" -> addNotice(captureOut { handleAgents(arg, workDir) })
            "/identity" -> addNotice(captureOut { handleIdentity(arg) })
            "/ui" -> addNotice(captureOut { handleUi(arg) })
            "/harness" -> {
                if (arg.isEmpty()) {
                    addNotice("Usage: /harness <task>")
                } else if (key.isEmpty()) {
                    addNotice("No API key. Use /auth <key> first.")
                } else {
                    saveCurrent()
                    runWorker("Running agent…") {
                        val cfg = AgentConfig(key, model, baseUrl, workDir, opts.maxSteps)
                        println(AgentHarness(cfg).run(arg).summary)
                    }
                }
            }
            "/boss" -> {
                if (arg.isEmpty()) {
                    addNotice("Usage: /boss <goal>")
                } else if (key.isEmpty()) {
                    addNotice("No API key. Use /auth <key> first.")
                } else {
                    saveCurrent()
                    runWorker("Running boss…") {
                        val cfg = AgentConfig(key, model, baseUrl, workDir, opts.maxSteps)
                        runBoss(cfg, arg, opts.maxTasks)
                    }
                }
            }
            "/magic" -> addNotice("/magic is not available. AXL does not override model refusals or access limits.")
            else -> addNotice("Unknown command. Type /help.")
        }
    }

    private fun sanitizeSession(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { DEFAULT_SESSION }

    private fun refreshEndpoint() {
        val p = providers.active()?.let { providers.get(it) }
        key = opts.key
            ?: p?.key?.takeIf { it.isNotBlank() }
            ?: System.getenv("NVIDIA_API_KEY")
            ?: loadConfig().getProperty("api_key")
            ?: ""
        baseUrl = opts.baseUrl
            ?: p?.url?.takeIf { it.isNotBlank() }
            ?: loadConfig().getProperty("base_url")?.takeIf { it.isNotBlank() }
            ?: AxlClient.BASE_URL
    }

    private fun providerListText(): String {
        val names = providers.names()
        if (names.isEmpty()) {
            return "No providers yet.\nAdd one with: /provider add <name> <base-url>\nExample: /provider add nvidia https://integrate.api.nvidia.com/v1"
        }
        val sb = StringBuilder()
        for (n in names) {
            val p = providers.get(n) ?: continue
            val mark = if (n == providers.active()) "* " else "- "
            val keyState = if (p.key.isNotBlank()) "key set" else "no key"
            sb.append(mark).append(n).append("  ").append(p.url).append("  (").append(keyState)
            if (p.model.isNotBlank()) {
                sb.append(", model ").append(p.model)
            }
            sb.append(")\n")
        }
        sb.append("Active: ").append(providers.active() ?: "none (using config)")
        return sb.toString()
    }

    private fun handleProviderCmd(arg: String) {
        val cleaned = arg.trim()
        if (cleaned.isEmpty() || cleaned == "list") {
            addNotice(providerListText())
            return
        }
        val parts = cleaned.split(Regex("\\s+"), limit = 3)
        when (parts[0]) {
            "add" -> {
                val name = parts.getOrNull(1)?.trim()?.lowercase()?.replace(Regex("[^a-z0-9._-]"), "-").orEmpty()
                val url = parts.getOrNull(2)?.trim()?.removeSuffix("/").orEmpty()
                if (name.isEmpty() || url.isEmpty() || !url.startsWith("http")) {
                    addNotice("Usage: /provider add <name> <base-url>")
                    return
                }
                if (providers.get(name) != null) {
                    addNotice("Provider $name exists. Use /provider key $name <key> to change the key, or /provider remove $name.")
                    return
                }
                prompt = PendingPrompt("API key for $name (hidden, empty to skip):", true) { value ->
                    providers.add(name, url, value, "")
                    providers.use(name)
                    refreshEndpoint()
                    addNotice("Provider $name added and set active.")
                }
                dirty = true
            }
            "use", "select" -> {
                val name = parts.getOrNull(1)?.trim()?.lowercase().orEmpty()
                val p = providers.get(name)
                if (p == null) {
                    addNotice("Provider not found: $name")
                    return
                }
                providers.use(name)
                if (p.model.isNotBlank()) {
                    model = p.model
                    saveConfig(null, model)
                }
                refreshEndpoint()
                addNotice("Provider $name is active (" + p.url + "). Model: $model" +
                    if (key.isEmpty()) "\nNo API key yet. Use /provider key $name <key>." else "")
            }
            "key" -> {
                val name = parts.getOrNull(1)?.trim()?.lowercase().orEmpty()
                val rest = parts.getOrNull(2)?.trim().orEmpty()
                val p = providers.get(name)
                if (p == null) {
                    addNotice("Provider not found: $name")
                    return
                }
                if (rest.isNotEmpty()) {
                    providers.add(name, p.url, rest, p.model)
                    if (name == providers.active()) {
                        refreshEndpoint()
                    }
                    addNotice("Key saved for $name.")
                } else {
                    prompt = PendingPrompt("API key for $name (hidden):", true) { value ->
                        if (value.isEmpty()) {
                            addNotice("No key given.")
                        } else {
                            providers.add(name, p.url, value, p.model)
                            if (name == providers.active()) {
                                refreshEndpoint()
                            }
                            addNotice("Key saved for $name.")
                        }
                    }
                    dirty = true
                }
            }
            "model" -> {
                val name = parts.getOrNull(1)?.trim()?.lowercase().orEmpty()
                val value = parts.getOrNull(2)?.trim().orEmpty()
                val p = providers.get(name)
                if (p == null) {
                    addNotice("Provider not found: $name")
                    return
                }
                if (value.isEmpty()) {
                    addNotice("Model for $name: " + p.model.ifBlank { "(not set)" })
                } else {
                    providers.add(name, p.url, p.key, value)
                    if (name == providers.active()) {
                        model = value
                        saveConfig(null, model)
                    }
                    addNotice("Model for $name set to $value.")
                }
            }
            "models" -> openModelsOverlay()
            "remove", "rm", "delete" -> {
                val name = parts.getOrNull(1)?.trim()?.lowercase().orEmpty()
                if (providers.get(name) == null) {
                    addNotice("Provider not found: $name")
                    return
                }
                providers.remove(name)
                refreshEndpoint()
                addNotice("Provider $name removed.")
            }
            else -> addNotice("Usage: /provider [list|add <name> <url>|use <name>|key <name>|<key>|model <name> <id>|models|remove <name>]")
        }
    }

    private fun openModelsOverlay() {
        val k = key
        val u = baseUrl
        val cached = readModelsCache()
        if (k.isEmpty()) {
            if (cached.isEmpty()) {
                addNotice("No API key and no cached model list. Use /provider add first.")
            } else {
                overlay = Overlay("Models (cached)", cached.map { Item(it, it) }, "Type to filter · ↑↓ select · Enter choose · Esc close")
            }
            return
        }
        busy = "Loading models..."
        dirty = true
        Thread {
            val res = AxlClient(k, u).listModels()
            synchronized(lock) {
                busy = null
                if (res.ok) {
                    saveModelsCache(res.models)
                    overlay = Overlay("Models", res.models.map { Item(it, it) }, "Type to filter · ↑↓ select · Enter choose · Esc close")
                } else {
                    addError("Error: " + res.error)
                    if (cached.isNotEmpty()) {
                        overlay = Overlay("Models (cached)", cached.map { Item(it, it) }, "Type to filter · ↑↓ select · Enter choose · Esc close")
                    }
                }
                dirty = true
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    private fun handleSessionsCmd(arg: String) {
        val t = arg.trim()
        if (t.isEmpty() || t == "list") {
            val items = ArrayList<Item>()
            for (n in sessionNames()) {
                val loaded = loadSession(n)
                val count = loaded?.second?.size ?: 0
                val m = loaded?.first ?: ""
                items.add(Item("$n  ($count messages" + (if (m.isNotEmpty()) ", $m" else "") + ")", n))
            }
            if (items.isEmpty()) {
                addNotice("No saved sessions yet.")
            } else {
                overlay = Overlay("Sessions", items, "Type to filter · ↑↓ select · Enter load · Esc close")
            }
            return
        }
        val parts = t.split(Regex("\\s+"), limit = 2)
        val name = parts.getOrNull(1)?.trim().orEmpty()
        when (parts[0]) {
            "load", "open", "resume" -> {
                if (name.isEmpty()) {
                    addNotice("Usage: /sessions load <name>")
                } else {
                    loadSessionByName(sanitizeSession(name))
                }
            }
            "save", "copy" -> {
                if (name.isEmpty()) {
                    addNotice("Usage: /sessions save <name>")
                } else {
                    val safe = sanitizeSession(name)
                    saveSession(safe, model, apiMessages())
                    addNotice("Saved current chat as session $safe.")
                }
            }
            "delete", "rm" -> {
                if (name.isEmpty()) {
                    addNotice("Usage: /sessions delete <name>")
                    return
                }
                val safe = sanitizeSession(name)
                if (safe == currentSession) {
                    addNotice("Cannot delete the session in use. Start another chat first with /new <name>.")
                } else {
                    val f = sessionFile(safe)
                    if (!f.exists()) {
                        addNotice("Session not found: $safe")
                    } else {
                        f.delete()
                        addNotice("Session $safe deleted.")
                    }
                }
            }
            else -> addNotice("Usage: /sessions [list|load <name>|save <name>|delete <name>]")
        }
    }

    private fun loadSessionByName(name: String) {
        val loaded = loadSession(name)
        if (loaded == null) {
            addNotice("Session not found: $name")
            return
        }
        saveCurrent()
        currentSession = name
        if (!loaded.first.isNullOrBlank()) {
            model = loaded.first!!
        }
        transcript.clear()
        loaded.second.forEach { m ->
            if (m.role == "user" || m.role == "assistant") {
                transcript.add(Entry(m.role, m.content))
            }
        }
        scrollBack = 0
        addNotice("Session $currentSession loaded (${transcript.size} messages). Model: $model")
    }

    private fun runWorker(label: String, block: () -> Unit) {
        if (busy != null) {
            addNotice("Still working: $busy")
            return
        }
        busy = label
        dirty = true
        Thread {
            val text = captureOut(block)
            synchronized(lock) {
                busy = null
                if (text.isNotBlank()) {
                    addNotice(text)
                }
                dirty = true
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    private fun captureOut(block: () -> Unit): String {
        val old = System.out
        val bos = ByteArrayOutputStream()
        val ps = PrintStream(bos, true, "UTF-8")
        System.setOut(ps)
        try {
            block()
        } catch (e: Exception) {
            ps.println("Error: " + (e.message ?: e.javaClass.simpleName))
        } finally {
            ps.flush()
            System.setOut(old)
        }
        return bos.toString("UTF-8").trimEnd()
    }

    // ---------- history file ----------

    private fun historyFile(): File = File(configDir(), "tui-history.txt")

    private fun loadHistory() {
        try {
            val f = historyFile()
            if (f.exists()) {
                f.readLines().forEach { if (it.isNotBlank()) history.add(it) }
                while (history.size > 200) {
                    history.removeAt(0)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun addHistory(text: String) {
        if (text.isBlank()) {
            return
        }
        if (history.lastOrNull() == text) {
            return
        }
        history.add(text)
        while (history.size > 200) {
            history.removeAt(0)
        }
        try {
            val f = historyFile()
            f.parentFile?.mkdirs()
            f.appendText(text + "\n")
            restrict(f)
        } catch (_: Exception) {
        }
    }

    // ---------- rendering ----------

    private fun sanitize(text: String): String {
        val sb = StringBuilder()
        for (ch in text) {
            when {
                ch == '\r' -> {}
                ch == '\t' -> sb.append("    ")
                ch == '\n' -> sb.append('\n')
                ch.code < 32 || ch.code == 127 -> {}
                ch == '\u001b' -> {}
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun wrap(text: String, width: Int): List<String> {
        val w = width.coerceAtLeast(8)
        val result = ArrayList<String>()
        val clean = sanitize(text)
        if (clean.isEmpty()) {
            result.add("")
            return result
        }
        for (para in clean.split("\n")) {
            if (para.isBlank()) {
                result.add("")
                continue
            }
            val line = StringBuilder()
            for (word in para.split(" ")) {
                if (word.isEmpty()) {
                    continue
                }
                if (line.isEmpty()) {
                    var rest = word
                    while (rest.length > w) {
                        result.add(rest.substring(0, w))
                        rest = rest.substring(w)
                    }
                    line.append(rest)
                } else if (line.length + 1 + word.length <= w) {
                    line.append(' ').append(word)
                } else {
                    result.add(line.toString())
                    line.setLength(0)
                    var rest = word
                    while (rest.length > w) {
                        result.add(rest.substring(0, w))
                        rest = rest.substring(w)
                    }
                    line.append(rest)
                }
            }
            result.add(line.toString())
        }
        return result
    }

    private fun render() {
        dirty = false
        val size = term.size()
        val cols = size.first.coerceAtLeast(40)
        val rows = size.second.coerceAtLeast(8)
        val chatH = rows - 4
        val bodyWidth = cols - 2

        val lines = ArrayList<VLine>()
        val blank = VLine("", 0)

        fun addEntry(e: Entry) {
            val (color, marker, bodyColor) = when (e.role) {
                "user" -> Triple(CSI + "36m", "› ", "")
                "assistant" -> Triple(CSI + "35m", "✧ ", "")
                "error" -> Triple(CSI + "31m", "! ", CSI + "31m")
                else -> Triple(CSI + "2m", "· ", CSI + "2m")
            }
            val wrapped = wrap(e.content, bodyWidth)
            for ((i, l) in wrapped.withIndex()) {
                if (i == 0) {
                    val prefix = color + marker + RESET
                    val body = if (bodyColor.isEmpty()) l else bodyColor + l + RESET
                    lines.add(VLine(prefix + body, 2 + l.length))
                } else {
                    val body = if (bodyColor.isEmpty()) l else bodyColor + l + RESET
                    lines.add(VLine("  " + body, 2 + l.length))
                }
            }
            lines.add(blank)
        }

        if (transcript.isEmpty() && !streaming) {
            lines.add(VLine(CSI + "1m" + "AXL AGL CLI $VERSION" + RESET, 15 + VERSION.length))
            lines.add(blank)
            lines.add(VLine(CSI + "2m" + "Chat with NVIDIA models in this terminal." + RESET, 41))
            lines.add(VLine(CSI + "2m" + "Type a message and press Enter. Type / for commands, /help for help." + RESET, 76))
            lines.add(blank)
            if (key.isEmpty()) {
                lines.add(VLine(CSI + "33m" + "No API key yet. Use /auth <key> here, or run: axl auth <api-key>" + RESET, 72))
            }
        }
        for (e in transcript) {
            addEntry(e)
        }
        if (streaming) {
            val text = streamText
            if (text.isBlank()) {
                val spin = SPINNER[spinnerFrame % SPINNER.length]
                lines.add(VLine(CSI + "35m✧ " + RESET + CSI + "2m" + "$spin Thinking…" + RESET, 2 + 12))
                lines.add(blank)
            } else {
                addEntry(Entry("assistant", text + "▌"))
            }
        }

        val screen = Array(rows) { blank }

        // Header.
        val left = " $BRAND CLI $VERSION   $model"
        val right = "$currentSession  ${if (key.isEmpty()) "no key" else "key ok"} "
        val gap = (cols - left.length - right.length).coerceAtLeast(1)
        val headText = (left + " ".repeat(gap) + right).take(cols)
        screen[0] = VLine(CSI + "7m" + CSI + "1m" + headText.padEnd(cols) + RESET, cols)

        // Chat pane.
        val total = lines.size
        val maxBack = (total - chatH).coerceAtLeast(0)
        if (scrollBack > maxBack) {
            scrollBack = maxBack
        }
        if (scrollBack < 0) {
            scrollBack = 0
        }
        val start = (total - chatH - scrollBack).coerceAtLeast(0)
        for (i in 0 until chatH) {
            val idx = start + i
            if (idx < total) {
                val l = lines[idx]
                val pad = (cols - l.width).coerceAtLeast(0)
                screen[1 + i] = VLine(l.ansi + " ".repeat(pad), cols)
            }
        }

        // Input separator.
        screen[rows - 3] = VLine(CSI + "2m" + "─".repeat(cols) + RESET, cols)

        // Input line with a visible cursor cell.
        val shown = if (prompt?.mask == true) "*".repeat(input.length) else input.toString()
        val maxWidth = cols - 3
        var startIdx = 0
        if (cursor >= maxWidth) {
            startIdx = cursor - maxWidth + 1
        }
        val vis = shown.substring(startIdx.coerceAtMost(shown.length), (startIdx + maxWidth).coerceAtMost(shown.length))
        val curPos = (cursor - startIdx).coerceIn(0, maxWidth)
        val before = vis.take(curPos)
        val at = if (curPos < vis.length) vis[curPos].toString() else " "
        val after = if (curPos < vis.length) vis.substring(curPos + 1) else ""
        val inputAnsi = CSI + "36m› " + RESET + before + CSI + "7m" + at + RESET + after
        screen[rows - 2] = VLine(inputAnsi, 2 + curPos + 1 + after.length)

        // Status line.
        val spin = SPINNER[spinnerFrame % SPINNER.length]
        val hint = when {
            overlay != null -> overlay!!.hint
            prompt != null -> prompt!!.label
            busy != null -> "$spin $busy   (Esc stops)"
            streaming -> "$spin Responding…   Esc or Ctrl+C stops"
            scrollBack > 0 -> "$scrollBack lines up · PgDn scrolls down"
            else -> "Enter send · / commands · Tab complete · PgUp scroll · Ctrl+C quit"
        }
        val status = (" $hint").take(cols)
        screen[rows - 1] = VLine(CSI + "7m" + status.padEnd(cols) + RESET, cols)

        // Overlay list.
        val ov = overlay
        if (ov != null) {
            drawOverlay(ov, screen, rows, cols, chatH)
        }

        val sb = StringBuilder()
        sb.append(CSI).append('H')
        for (r in 0 until rows) {
            sb.append(screen[r].ansi).append(CSI).append("K")
            if (r < rows - 1) {
                sb.append("\r\n")
            }
        }
        out.print(sb.toString())
        out.flush()
    }

    private fun drawOverlay(ov: Overlay, screen: Array<VLine>, rows: Int, cols: Int, chatH: Int) {
        val items = ov.filtered()
        if (items.isEmpty()) {
            ov.selected = 0
        } else if (ov.selected >= items.size) {
            ov.selected = items.size - 1
        }
        val boxW = (cols - 6).coerceIn(24, 74)
        val inner = boxW - 2
        val maxItems = (chatH - 5).coerceAtLeast(1)
        val firstIdx = if (items.isEmpty()) {
            0
        } else {
            (ov.selected - maxItems / 2).coerceIn(0, (items.size - maxItems).coerceAtLeast(0))
        }
        val shownItems = items.drop(firstIdx).take(maxItems)

        fun fit(s: String): String {
            val t = s.replace("\n", " ").replace("\t", " ")
            return if (t.length > inner) t.substring(0, inner) else t.padEnd(inner)
        }

        val plain = ArrayList<Pair<String, String>>()
        plain.add("dim" to ("┌─ " + ov.title + " " + "─".repeat((boxW - ov.title.length - 5).coerceAtLeast(0)) + "┐"))
        val q = ov.query.toString()
        plain.add("normal" to ("│ " + fit(if (q.isEmpty()) "type to filter…" else q) + " │"))
        plain.add("dim" to ("├" + "─".repeat(boxW - 2) + "┤"))
        if (shownItems.isEmpty()) {
            plain.add("dim" to ("│ " + fit("(no matches)") + " │"))
        }
        for ((i, item) in shownItems.withIndex()) {
            val idx = firstIdx + i
            val line = "│ " + fit(item.label) + " │"
            if (idx == ov.selected) {
                plain.add("sel" to line)
            } else {
                plain.add("normal" to line)
            }
        }
        plain.add("dim" to ("└" + "─".repeat(boxW - 2) + "┘"))

        val boxH = plain.size
        val top = 1 + ((chatH - boxH) / 2).coerceAtLeast(0)
        val padL = ((cols - boxW) / 2).coerceAtLeast(0)
        val padR = (cols - padL - boxW).coerceAtLeast(0)
        for ((i, entry) in plain.withIndex()) {
            val row = top + i
            if (row < 1 || row > rows - 4) {
                continue
            }
            val ansi = when (entry.first) {
                "sel" -> CSI + "7m" + entry.second + RESET
                "dim" -> CSI + "2m" + entry.second + RESET
                else -> entry.second
            }
            val line = " ".repeat(padL) + ansi + " ".repeat(padR)
            screen[row] = VLine(line, cols)
        }
    }
}

// Reads raw bytes from the terminal and turns them into keys.
private fun readKeys(inp: InputStream, q: LinkedBlockingQueue<Key>) {
    try {
        while (true) {
            val b = inp.read()
            if (b < 0) {
                q.put(Key.Eof)
                return
            }
            when {
                b == 27 -> q.put(readEscape(inp))
                b == 13 || b == 10 -> q.put(Key.Enter)
                b == 9 -> q.put(Key.Tab)
                b == 127 || b == 8 -> q.put(Key.Backspace)
                b == 3 -> q.put(Key.CtrlC)
                b == 4 -> q.put(Key.CtrlD)
                b == 12 -> q.put(Key.CtrlL)
                b == 21 -> q.put(Key.CtrlU)
                b == 23 -> q.put(Key.CtrlW)
                b == 1 -> q.put(Key.CtrlA)
                b == 5 -> q.put(Key.CtrlE)
                b in 32..126 -> q.put(Key.Ch(b.toChar()))
                b >= 128 -> {
                    val extra = ByteArray(utf8Length(b) - 1)
                    var n = 0
                    while (n < extra.size) {
                        val nb = inp.read()
                        if (nb < 0) {
                            break
                        }
                        extra[n++] = nb.toByte()
                    }
                    val all = ByteArray(1 + n)
                    all[0] = b.toByte()
                    System.arraycopy(extra, 0, all, 1, n)
                    val text = String(all, Charsets.UTF_8)
                    if (text.isNotEmpty()) {
                        q.put(Key.Ch(text[0]))
                    }
                }
                else -> q.put(Key.Unknown)
            }
        }
    } catch (_: Exception) {
        try {
            q.put(Key.Eof)
        } catch (_: Exception) {
        }
    }
}

private fun utf8Length(first: Int): Int = when {
    first and 0xE0 == 0xC0 -> 2
    first and 0xF0 == 0xE0 -> 3
    first and 0xF8 == 0xF0 -> 4
    else -> 1
}

private fun readEscape(inp: InputStream): Key {
    try {
        if (inp.available() == 0) {
            Thread.sleep(20)
        }
        if (inp.available() == 0) {
            return Key.Esc
        }
        val b1 = inp.read()
        if (b1 != '['.code && b1 != 'O'.code) {
            return Key.Esc
        }
        val sb = StringBuilder()
        while (sb.length < 10) {
            if (inp.available() == 0) {
                Thread.sleep(5)
            }
            val b = inp.read()
            if (b < 0) {
                break
            }
            val c = b.toChar()
            if (c in '@'..'~') {
                sb.append(c)
                break
            }
            sb.append(c)
        }
        return when (sb.toString()) {
            "A" -> Key.Up
            "B" -> Key.Down
            "C" -> Key.Right
            "D" -> Key.Left
            "H", "1~", "7~" -> Key.Home
            "F", "4~", "8~" -> Key.End
            "3~" -> Key.Delete
            "5~" -> Key.PgUp
            "6~" -> Key.PgDn
            else -> Key.Unknown
        }
    } catch (_: Exception) {
        return Key.Esc
    }
}
