package com.axl.cli

import com.axl.sdk.AxlClient
import com.axl.sdk.AxlMessage
import java.io.File
import java.util.Properties
import kotlin.system.exitProcess

private const val VERSION = "1.7"
private const val SYSTEM_PROMPT = "You are a helpful assistant. Give short, clear answers."
private const val MAX_MESSAGES = 20

private class Options {
    var model: String? = null
    var key: String? = null
    var baseUrl: String? = null
    val rest = ArrayList<String>()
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
            else -> if (command.isEmpty() && !a.startsWith("-")) command = a else opts.rest.add(a)
        }
        i++
    }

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
            val prompt = opts.rest.joinToString(" ").trim()
            if (prompt.isEmpty()) {
                println("Usage: axl run \"your prompt\"")
                exitProcess(1)
            }
            val key = apiKeyOf(opts, config)
            if (key.isEmpty()) {
                missingKey()
                return
            }
            val model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
            val messages = listOf(AxlMessage("system", SYSTEM_PROMPT), AxlMessage("user", prompt))
            val printer = StreamPrinter()
            val res = AxlClient(key, baseUrl).chat(model, messages, onDelta = printer::show)
            println()
            if (!res.ok) {
                println("Error: " + res.text)
                exitProcess(1)
            }
        }
        "chat", "" -> startChat(opts, config, baseUrl)
        else -> {
            println("Unknown command: $command")
            printHelp()
            exitProcess(1)
        }
    }
}

private fun startChat(opts: Options, config: Properties, baseUrl: String) {
    val key = apiKeyOf(opts, config)
    if (key.isEmpty()) {
        missingKey()
        return
    }
    var model = opts.model ?: config.getProperty("model") ?: AxlClient.DEFAULT_MODEL
    val messages = ArrayList<AxlMessage>()
    messages.add(AxlMessage("system", SYSTEM_PROMPT))

    println("AXL CLI $VERSION")
    println("Model: $model")
    println("Type /help for commands, /exit to quit.")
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
            println("New chat.")
            continue
        }
        if (text == "/model" || text.startsWith("/model ")) {
            val arg = text.removePrefix("/model").trim()
            if (arg.isNotEmpty()) {
                model = arg
                saveConfig(null, model)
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
        val printer = StreamPrinter()
        val res = AxlClient(key, baseUrl).chat(model, messages, onDelta = printer::show)
        println()
        if (res.ok) {
            messages.add(AxlMessage("assistant", res.text))
            while (messages.size > MAX_MESSAGES + 1) {
                messages.removeAt(1)
            }
        } else {
            println("Error: " + res.text)
            messages.removeAt(messages.size - 1)
        }
    }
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
        // Only the owner can read or write the file.
        f.setReadable(false, false)
        f.setReadable(true, true)
        f.setWritable(false, false)
        f.setWritable(true, true)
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
          axl run "prompt"          Send one prompt and print the reply
          axl models                List model IDs from NVIDIA
          axl test                  Check the key and the selected model
          axl auth <api-key>        Save the NVIDIA API key on this machine
          axl help                  Show this help
          axl version               Show the version

        Options:
          -m, --model <id>          Use this model for this run
          -k, --key <key>           Use this API key for this run
          --base-url <url>          Use another API base URL

        The key is read from --key, then NVIDIA_API_KEY, then the config file.
        """.trimIndent()
    )
}

private fun printChatHelp() {
    println(
        """
        Commands:
          /model [id]   Show the model, or switch to another model
          /models       List model IDs from NVIDIA
          /new          Start a new chat
          /help         Show this help
          /exit         Quit
        """.trimIndent()
    )
}
