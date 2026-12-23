# AXL

AXL is a small chat client for the NVIDIA API. The repository has three parts that share one SDK:

| Part | Folder | What it is |
| --- | --- | --- |
| SDK | `sdk/` | Kotlin library that talks to the NVIDIA chat API. Works on the JVM and on Android. |
| CLI | `cli/` | Terminal chat tool `axl`, in the spirit of OpenCode: interactive chat, one-shot `run`, slash commands. |
| APK | `app/` | Android chat app with a clean, chat-first interface, streaming replies, Stop and Retry. |

No API key is stored in the repository or in the APK. You enter the key in the app, or save it on your machine for the CLI.

## Get the APK

Build the current app source with `./gradlew :app:assembleDebug`, then install `app/build/outputs/apk/debug/app-debug.apk` on your Android phone (7.0 or newer). The APK uses the NVIDIA API key you enter in Settings.

## CLI

Requirements: JDK 17.

To make `axl` available from new terminals on Linux or macOS:

```bash
./install-cli.sh
```

One-line install (downloads `dist/axl-cli.zip`):

```bash
curl -fsSL https://raw.githubusercontent.com/iagr-hash/AXL/gh-pages/install-cli.sh | sh
```

On Windows, run `.\install-cli.ps1` in PowerShell. Both installers put AXL on your user PATH; open a new terminal, then run:

```bash
axl auth nvapi-your-key
axl
```

Typing `axl` starts the full-screen interactive UI (CLI 2.2): header bar, scrolling chat pane, input box, status line, slash-command menu with Tab completion, and filterable `/models` and `/sessions` pickers. Use `axl --plain` for the line prompt. To build the CLI distribution from source instead, run `./gradlew :cli:installDist`; its launcher is written to `cli/build/install/axl/bin/axl`.

The key is also read from the `NVIDIA_API_KEY` environment variable or the `--key` flag. The config file is `~/.config/axl/config.properties` and only the owner can read it.

Commands:

```text
axl [chat]                Start an interactive chat
echo "prompt" | axl       Send a piped prompt and print the reply
axl run "prompt"          Send one prompt and print the reply
axl models                List model IDs from NVIDIA
axl test                  Check the key and the selected model
axl auth <api-key>        Save the NVIDIA API key on this machine
axl harness "task"        Run one agent with tools
axl boss "goal"           Boss plans tasks and runs one agent for each task
```

Options: `-m, --model <id>`, `-k, --key <key>`, `-s, --session <name>`, `--base-url <url>`, `--max-tasks <n>`, `--steps <n>`.

Prompt from a pipe: `echo "prompt" | axl` or `cat notes.txt | axl run` sends one prompt and exits. The prompt can also come from a file: `axl < notes.txt`.

Sessions: the interactive chat saves its history in `~/.config/axl/sessions/<name>.json` after each reply. The next start opens the same session with the saved model and messages. Use `-s <name>` to keep separate chats. `/new` clears the current session.

Stop a reply: press Ctrl+C while the reply is streaming. The CLI stops the request and saves the partial reply in the session.

Inside the interactive chat: `/model [id]`, `/models`, `/new`, `/help`, `/exit`.

### Agents: harness and boss

`axl harness "task"` runs one agent in the current folder. The agent works in a loop: it asks the model for the next step, runs the tools the model asks for, and sends the results back. It stops when the model gives a final reply. The tools are `run_command` (shell command, 60 second limit), `read_file`, `write_file` and `list_dir`. Use `--steps <n>` to change the step limit (default 12). `axl agent` is the same command.

`axl boss "goal"` starts a boss agent. The boss first breaks the goal into a short task list (JSON). Then it starts one worker agent for each task, one after another, in the same folder. Each worker uses the same tools as `axl harness`. In the end the boss reads all worker reports and prints one final answer. Use `--max-tasks <n>` to limit the task list (default 6).

The API calls for agents do not stream. The CLI prints `[tool] name ...` before each tool call. Press Ctrl+C to stop a run.

### Shell completion (bash and zsh)

The CLI completes commands, options, shell names, saved sessions and model IDs. Model ID completion uses the list saved by the last `axl models` command, so it works offline.

Bash, current session only:

```bash
eval "$(axl completion bash)"
```

Bash, for every new shell:

```bash
axl completion bash > ~/.local/share/bash-completion/completions/axl
```

zsh, current session only:

```zsh
eval "$(axl completion zsh)"
```

zsh, for every new shell (the file name must be `_axl`):

```zsh
mkdir -p ~/.zsh/completions
axl completion zsh > ~/.zsh/completions/_axl
```

Add `fpath=(~/.zsh/completions $fpath)` and `autoload -Uz compinit && compinit` to `~/.zshrc` if they are not there yet. Run `axl completion` without an argument to pick the script from `$SHELL`.

## SDK

```kotlin
import com.axl.sdk.AxlClient
import com.axl.sdk.AxlMessage

val client = AxlClient(apiKey)
val result = client.chat(
    model = AxlClient.DEFAULT_MODEL,
    messages = listOf(AxlMessage("user", "Hello")),
    onDelta = { fullTextSoFar -> print(fullTextSoFar) }
)
if (!result.ok) println(result.text)
```

`AxlClient` has `chat`, `testKey`, `listModels` and `cancel`. `AxlResult` tells you if the call failed (`ok`), if the user stopped it (`cancelled`), and if a retry makes sense (`retryable`).

## Build

```bash
./gradlew :sdk:build :cli:installDist :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. A copy is in `dist/AXL.apk`.

## Notes

- The default model is `nvidia/nemotron-3.5-lightning-30b-a3b`. You can change it in the app or with `/model` in the CLI.
- The API endpoint is `https://integrate.api.nvidia.com/v1`.
- If a request fails because of the network, the app keeps your message and shows a Retry button. The Stop button keeps the partial reply.
