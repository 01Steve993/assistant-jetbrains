# CodeTwill

A free, open-source coding assistant for JetBrains IDEs. CodeTwill runs inside your IDE and connects directly to DeepSeek, OpenAI, Alibaba Cloud Model Studio, OpenRouter, an OpenAI-compatible service or Ollama. Its user interface is in Simplified Chinese.

[中文说明](README.md) · [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/37790-codetwill) · [Download 0.4.2](https://github.com/01Steve993/assistant-jetbrains/releases/download/v0.4.2/codetwill-0.4.2.zip) · [Privacy policy](docs/privacy.md) · [MIT license](LICENSE)

## CodeTwill 0.4.2

CodeTwill can ask the same model once per task to correct a malformed search request, an unverified citation or an invalid edit response format. This request may incur charges and counts toward the existing round and evaluation budget limits. Unknown tools and unsafe edits remain blocked.

Edit follows Ask until you select a model or reasoning level in Edit. The two modes share a provider. Open **用量** below a response for per-round token usage, latency, tool calls and a manual OTLP JSON export. Ask and Edit now support Alibaba Cloud Model Studio (Beijing) and OpenRouter. Configure inline completion separately. OpenRouter requires a key for discovery. Both the plugin and the evaluator check the [key-specific model catalog](https://openrouter.ai/docs/api_reference/models). Select another model if a saved one is no longer listed. OpenRouter request costs take precedence over estimates. The plugin can use catalog prices or built-in reference rates for supported models. Costs show CNY for Model Studio and USD for other cloud services. Missing data leaves costs unknown. To override estimates, use **更多 → 自定义模型单价…**.

The [evaluation harness](docs/evaluation.md) runs 36 synthetic Python, Java and Kotlin tasks in an isolated PyCharm profile with simulated replies by default. After an SDK build, open [benchmark.command](scripts/benchmark.command) on macOS to check the catalog or compare multiple models from one provider. Live cloud runs require a separate key and a shared budget. Local budget checks rely on estimates. JSON and Markdown reports stay on your machine.

The [read-only MCP server](docs/mcp.md) is off by default and exposes six search tools over authenticated loopback HTTP for one project at a time per server.

## Getting started

1. In **Settings → Plugins**, search Marketplace for CodeTwill by 01Steve993. Marketplace updates may take time to clear review. To install the GitHub build, open the gear menu, choose **Install Plugin from Disk**, select the signed ZIP and restart if prompted. For GitHub updates, add the [repository feed](https://github.com/01Steve993/assistant-jetbrains/releases/latest/download/updatePlugins.xml) to **Manage Plugin Repositories**.
2. Open **CodeTwill**. Select a provider and enter your key, or select your running Ollama instance. Model discovery contacts the specified address. Pick separate models for chat and inline suggestions.
3. Read the data notice and choose **同意并启用 CodeTwill** to opt in. Upgrading from Assistant preserves your keys and history. Open **Settings → Tools → CodeTwill** and explicitly enable sending project context to resume. You can revoke consent there at any time.
4. For sensitive projects, add an empty `.noai` file to the project root before enabling access. Use **CodeTwill · 项目隐私** to restrict individual projects or add exclusions.

## Working with code

- **问答 (Ask)** searches allowed project files and provides source references. The active file follows your editor automatically. Use `@` for other files or symbols.
- **Ctrl+A or ⌘A** selects the current conversation across messages, code and tables. In the composer it selects only the draft.
- **Pasting into chat** can turn code copied from a project editor into a clickable reference such as `profile.py#12-18`, even after clearing the selection or switching tabs. Sending the prompt includes the selected snippet within the context budget. Editing the link detaches the selection. The usual active-file rules still apply.
- **Settings → Tools → CodeTwill** has separate switches for line references and basic text formatting. Basic formatting is on by default. Reply tables appear as grids and are sent as Markdown. Double-click a grid to edit its Markdown. Right-click in the composer to paste literal text once, with or without emphasis. Both match the active file label. The displayed link hides the directory. Requests and saved prompts keep project-relative paths to distinguish duplicate filenames.
- **编辑 (Edit)** proposes cross-file changes. Inspect the native diff, apply individual hunks or whole files, and confirm deletions separately. Verify changes with your own tests.
- **Inline completion** supports Java, Kotlin and Python. DeepSeek uses its native prefix/suffix API. For the official OpenAI service, recognized text models use Chat Completions to generate the missing code from the prefix and suffix. These requests incur model usage charges. Custom endpoints still require native prefix/suffix completion. Press Tab to accept a suggestion.
- **Inline reasoning** has its own selector for supported models. It starts at the lowest supported level. Changing the chat or edit level leaves inline preferences alone.
- **Context length** is a per-model token budget under Settings or the sidebar's More menu. The default is 32,768, including output space and an estimation margin. Set it within the provider's actual context window. CodeTwill trims old search results locally to make room for recent instructions and new evidence. It may ask the same model to update a summary of earlier turns once per task. This counts toward the six-request limit and can incur charges. Oversized summaries are replaced by local excerpts. The original transcript stays in local history and is used when it fits.
- **Completion length** is under **Settings → Tools → CodeTwill → 行内补全**. Set **Token 上限** to 1–4096 (default 512). With **按上下文自动调低** enabled, the plugin chooses 64, 128, 256 or 512 tokens based on nearby code and respects your ceiling. Uncheck it to use the same limit for every inline suggestion.

![Project chat in an isolated PyCharm sample](docs/screenshots/project-chat.png)

![Reviewing two proposed file changes](docs/screenshots/review-dark.png)

Screenshots show a synthetic project and simulated model replies in native PyCharm components. The plugin is free. Providers may charge for inference and apply their own data policies. CodeTwill sends no telemetry to the maintainer and uses no developer-operated model relay.

## Compatibility and support

Targets IntelliJ Platform 262–263. See the [verification report](docs/verification.md) for tested IDE builds and limitations. The plugin ID remains `dev.luke.assistant`. Report bugs via [GitHub Issues](https://github.com/01Steve993/assistant-jetbrains/issues) without credentials, private code or chat logs. For private support, email [01Steve993](mailto:manmail9930@gmail.com).
