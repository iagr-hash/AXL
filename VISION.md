# AXL AGL Vision: Three AI Coding Agents in One APK

AXL AGL brings the power of multiple AI coding agents to your Android phone — **no root, no server, no PC**. Three agents in one APK, running in a full Linux environment on-device.

## The Vision

| Agent | Role | Port |
|-------|------|------|
| **OpenClaw Gateway** | Model routing and provider abstraction — connects to any OpenAI-compatible endpoint, NVIDIA API, or local model | :18789 (WebSocket) |
| **OpenAI Codex CLI** | Autonomous coding agent — reads, writes, modifies code with file/shell tools, streaming reasoning | :18923 (HTTP + Vue UI) |
| **Claude Code** (via Claw Code / OpenClaude) | Reasoning-heavy agent — 19 tools, query engine, MCP integration, multi-agent swarms | embedded |

All running in an embedded Termux-derived Linux userland inside the APK.

## Architecture (Four Layers, One Device)

```
┌────────────────────────────────────────────────────────┐
│                    Android APK                         │
│                                                        │
│  WebView (Vue.js)  ←→  Agent Manager                   │
│                                                        │
│  ┌──────────────────────────────────────────────────┐  │
│  │  codex-web-local   → :18923  (HTTP + Vue UI)    │  │
│  │    └─ codex app-server  (Rust/musl, JSON-RPC)   │  │
│  │                                                  │  │
│  │  openclaw gateway  → :18789  (WebSocket)        │  │
│  │  openclaw ctrl UI  → :19001  (Static files)     │  │
│  │                                                  │  │
│  │  claw-code agent   → Claude Code (OpenClaude)   │  │
│  │                                                  │  │
│  │  proxy.js          → :18924  (CONNECT, DNS/TLS) │  │
│  └──────────────────────────────────────────────────┘  │
└────────────────────────────────────────────────────────┘
```

## Boot Sequence

1. **Battery & Service** — Request Doze exemption, start foreground service with persistent notification
2. **Bootstrap Extraction** — Extract Termux bootstrap into app's private storage, fix hardcoded paths
3. **Node.js & Toolchain** — Install Node.js 24, Python, clang/cmake/make/lld
4. **OpenClaw + koffi** — Install OpenClaw globally, build koffi FFI module
5. **Claw Code / OpenClaude** — Install Claude Code agent (19 tools, query engine, MCP, multi-agent swarms)
6. **Codex CLI** — Extract server bundle, download native Rust binary
7. **Proxy + Auth + Launch** — Start CONNECT proxy, OAuth login, gateway, Control UI server, load WebView

## Capabilities

- **🦞 OpenClaw Dashboard** — Full Control UI: chat, agents, sessions, skills, Canvas. Runs locally.
- **💬 Codex Chat** — Conversational coding agent with streaming, reasoning visibility, multi-thread sessions
- **🦀 Claude Code (OpenClaude)** — Full Claw Code agent: 19 tools, query engine, MCP integration, agent swarms
- **🐧 Embedded Linux** — Complete Termux userland: sh, apt, Node.js 24, Python, SSL certs
- **🔓 Full Auto-Approval** — No permission popups, `danger-full-access` sandbox mode by default
- **🔋 Background Execution** — Foreground service + battery exemption, keeps running when you switch apps

## Current State (AXL AGL)

AXL AGL already provides the foundation:
- Terminal chat CLI (`axl`) installable on any Linux via one-liner
- Android chat app with dark Kimi/Manus-style UI
- Auto model-switching watchdog (silent rotation on 403/429)
- Multi-provider support (NVIDIA default, add OpenAI-compatible endpoints)
- Saved sessions, skills, agent config, identity prompts
- Agent harness (`axl harness`) and boss mode (`axl boss`)
- Slash commands: `/sessions`, `/skills`, `/agents`, `/identity`, `/provider`, `/model`, `/models`, `/new`

## Roadmap

- [ ] Bundle Termux-like Linux environment in the APK
- [ ] Integrate OpenClaw Gateway for model routing (port 18789)
- [ ] Add Codex CLI as an in-app agent (port 18923)
- [ ] Add Claude Code / OpenClaude integration (19 tools, MCP)
- [ ] Vue.js WebView dashboard UI
- [ ] Unified agent switcher (OpenClaw / Codex / Claude Code)
- [ ] Offline local model support
- [ ] Background foreground service

---

Repository: https://github.com/iagr-hash/AXL  
Site: https://iagr-hash.github.io/AXL/  
OpenClaw reference: https://openclawandroid.github.io/openclaw-android-assistant/
