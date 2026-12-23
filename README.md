# AXL

AXL is a small chat client for the NVIDIA API. The repository has three parts that share one SDK:

| Part | Folder | What it is |
| --- | --- | --- |
| SDK | `sdk/` | Kotlin library that talks to the NVIDIA chat API. Works on the JVM and on Android. |
| CLI | `cli/` | Terminal chat tool `axl`, in the spirit of OpenCode: interactive chat, one-shot `run`, slash commands. |
| APK | `app/` | Android app with a neon dashboard, streaming replies, Stop and Retry. |

No API key is stored in the repository or in the APK. You enter the key in the app, or save it on your machine for the CLI.

## Get the APK

Download `dist/AXL.apk` from this repository and open it on your Android phone (7.0 or newer). If an older AXL is installed, the new APK updates over it.

## CLI

Requirements: JDK 17 or newer.

Install `axl` so it opens the AXL AGL terminal UI from any terminal:

```bash
./gradlew :cli:installDist
sh install.sh                 # Linux and macOS: installs to ~/.local/share/axl, adds ~/.local/bin to PATH
./install-cli.ps1             # Windows: installs to %LOCALAPPDATA%\AXL, adds it to PATH
axl auth nvapi-your-key
axl
```

One-line install on any Linux or macOS computer with Java 17 or newer:

```bash
curl -fsSL https://raw.githubusercontent.com/iagr-hash/AXL/gh-pages/install-cli.sh | sh
```

The script downloads `dist/axl-cli.zip` from the project page and installs `axl` in `~/.local/bin`. You can also pass a local archive: `sh install.sh /path/to/axl-cli.zip`. If Java 17 is not found, it downloads a private Java 17 runtime into `~/.local/share/axl-jre` and uses it.

Run `axl` in a terminal to open the full-screen UI: header bar (model, session, key state), scrolling chat pane with streaming replies, input box with history, status line, slash-command menu with Tab completion, and filterable pickers for `/models` and `/sessions`. Use `axl --plain` (or `AXL_PLAIN=1`) for the simple line prompt. Piped input still runs one-shot mode.

The key is also read from the `NVIDIA_API_KEY` environment variable or the `--key` flag. The config file is `~/.config/axl/config.properties` and only the owner can read it.

Commands:

```text
axl [chat]                Start the AXL AGL terminal UI (interactive chat)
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

Inside the interactive chat (the AXL AGL terminal UI):

```text
/model [id]              Show the model, or switch to another model
/models [n|id]           List models, or pick one by number or ID
/new [name]              Start a new chat (optionally in a new session)
/sessions                List saved chats
/sessions load <name>    Save the current chat, then load another session
/sessions save <name>    Save the current chat as a named session
/sessions delete <name>  Delete a saved session
/skills                  List skills
/skills add <name> <text> Save a skill (added to the system prompt)
/skills show <name>      Show one skill; /skills remove <name> deletes it
/agents                  Show AGENTS.md for the current folder
/agents add <rule>       Add a rule to AGENTS.md; /agents clear empties it
/identity                Show the assistant identity
/identity set <text>     Save the identity; /identity add <text> | clear
/boss <goal>             Boss plans tasks and runs one agent for each task
/harness <task>          Run one agent with tools in the current folder
/provider                List providers and the active one
/provider add <name> <base-url>  Add a provider (asks for the API key, hidden)
/provider use <name>     Switch the active provider
/provider key <name>     Change a provider key (hidden input)
/provider model <name> <id>  Set the default model for a provider
/provider models         List models of the active provider
/provider remove <name>  Delete a provider
/ui                      Show the banner and prompt label
/ui banner <text>        Change the startup banner
/ui prompt <text>        Change the prompt label; /ui reset restores defaults
/help                    Show this help
/exit                    Quit
```

The `/magic` command is not available. AXL does not override model refusals, access limits or rate limits.

Skills are saved in `~/.config/axl/skills/<name>.md`, the identity in `~/.config/axl/identity.md`, and providers in `~/.config/axl/providers.properties` (owner-only access). Providers are named OpenAI-compatible endpoints, so any vendor with a compatible `/chat/completions` and `/models` API can be added.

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

- The default model is `nvidia/nemotron-3.5-lightning-30b-a3b`. You can change it in the app or with `/model` in the CLI. The CLI is AXL AGL CLI 2.2.
- The API endpoint is `https://integrate.api.nvidia.com/v1`.
- If a request fails because of the network, the app keeps your message and shows a Retry button. The Stop button keeps the partial reply.
