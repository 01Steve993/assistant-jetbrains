# CodeTwill

A free, open-source coding assistant for JetBrains IDEs. CodeTwill runs inside your IDE and connects directly to DeepSeek, OpenAI, Alibaba Cloud Model Studio, OpenRouter, an OpenAI-compatible service or Ollama. Its user interface is in Simplified Chinese.

[中文说明](README.md) · [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/37790-codetwill) · [Latest public release](https://github.com/01Steve993/assistant-jetbrains/releases/latest) · [Privacy policy](docs/privacy.md) · [MIT license](LICENSE)

## 1.1.0 local release candidate

After changing a signature, click the next caller in the editor or search for **CodeTwill · 下一处编辑** in Find Action. Preview a change before accepting it. Tab and partial acceptance still control regular completion. Prediction uses local evidence first and can issue up to 20 extra requests per IDE configuration per day to the selected completion provider. Turn it off under **Settings → Tools → CodeTwill**.

Use **Alt + Enter** to amend a running task or **Enter** to queue the next request. Queues are in memory only. In Edit you can connect a loopback MCP server, approve arguments and separately approve forwarding its text result to your model. External tools can have side effects. See the [upgrade guide](docs/upgrade-1.1.md#english) and [local acceptance record](benchmarks/release-1.1/README.md).

**Edit** can propose a plan, ask to run a command on a temporary project copy, then show the verified changes for review. For small edits, review first and optionally run checks after acceptance. The default chooses based on risk, file operations and test intent. You can change the order. **Ask** and the built-in project search MCP server remain read-only.

Review the executable, arguments, working directory, changed files and possible side effects before granting access. An approved command runs as your local user. Even a test on a copy can access the network or external files. Rejecting a patch cannot undo those effects. No automatic fallback to the working tree. See the [execution guide](docs/verification-1.0.md#english), [privacy policy](docs/privacy.md) and [validation plan and evidence](benchmarks/release-1.0/README.md). Marketplace and GitHub downloads may refer to earlier versions.

The [initial comparison](benchmarks/release-1.0/results.md) missed the release criteria. In an [incremental evaluation](benchmarks/routing-1.0/README.md) on the same tasks, Auto passed all three attempts on 57 of 72 tasks, up from 39. Fixed Kimi passed 60. After citation fixes, [a targeted retest](benchmarks/routing-1.0/recheck/README.md) on the 15 tasks where Auto had missed at least one attempt yielded 38/45 passes. Fixed Kimi had passed 27/45 on the previous comparison build. Only Auto was rerun. The local build remains unreleased.

## Automatic selection

Select **自动** for local risk assessment and model selection within the current API service. Explicit model choices and inline completion stay independent. The usage panel shows the actual model, reasoning level, cost source and latency for each round.

The [1.1 segmented evaluation](benchmarks/release-1.1/live/README.md) used the same 72 tasks three times per strategy and service. Auto passed eight more attempts on direct DeepSeek, five more on OpenRouter and nine fewer on direct OpenAI. One DeepSeek client failure counted against the fixed model and had no usage report. The [streaming fix](benchmarks/release-1.1/stream-fix.md) was tested offline after the run.

The [72-task OpenRouter report](benchmarks/routing-v1/README.md) covers one run per fixed model. The plugin includes [development results](benchmarks/routing-1.0/README.md) from 2,592 attempts on OpenRouter. It compares task outcomes, consistency and cost for eligible configurations of Kimi K3.2 Flash, GLM 5.4 and DeepSeek V4.1 Flash. Ordinary chat, images and unmatched catalogs use capability and price rules. With calibrated alternatives, a high-risk task retries on the original model first. The same verified error recurring or two consecutive eligible failures of different types can trigger one switch within the same service. The [paired evaluation](benchmarks/routing-v6/README.md) compares these policies on shared failures. The [evaluation guide](docs/routing.md) covers budget checks and acceptance criteria.

On direct OpenAI and DeepSeek connections, Auto can select a second model from the same provider after a failed correction. The local candidate adds 864 historical fixed-model development attempts across the two direct services. When evidence is missing, the usage panel distinguishes direct rules and unmeasured backups. It uses supported reasoning levels and current token prices. A higher reasoning setting on a different model has no measured quality guarantee. Manual selection, images and custom endpoints stay outside this rule.

## 0.5.3 development build

The [five-task stability check](benchmarks/agent-64-v4/stability-five/README.md) compares three attempts per model and task across two builds. Both builds passed 59 of 60 attempts. The report includes individual costs and an analysis of the two misses.

The [64-task comparison](benchmarks/agent-64-v4/README.md) adds eight package-style edits and eight multi-file retrieval tasks to the existing 48 tasks. Run `./scripts/eval.sh --suite context` for offline replay. The style tasks run hidden behavior tests and check package conventions separately. The [full rerun](benchmarks/agent-64-v4/full-recheck/README.md) compares results and costs after the retrieval and import fixes.

Sidebar requests reserve output space according to the task, reasoning level, provider metadata and remaining context. Typical initial caps are 4,096, 8,192 or 16,384 tokens. If the service explicitly reports an output limit before any visible answer, CodeTwill can discard the unfinished reply and retry once with up to twice the allowance. The ceiling is the smallest of half the configured window, 32,768 tokens and any known provider limit.

With smart selection enabled, call-site questions can trigger a paired declaration and reference search, including file-local Python and Kotlin import aliases. The agent checks for missing or repeated citations in explicit requests for all call sites when the results are unambiguous and complete. See the [failed-task retest](benchmarks/agent-64-v4/recheck/README.md).

The agent can request one correction for a malformed response, an unverified citation, an ambiguous edit, a missing file ID from search or a new Java diagnostic. It also checks for missing imports when an edit uses a Python package example. For unresolved Java names it requests a correction only if a single unambiguous `java.base` import makes the revised sources pass an in-memory check. The agent can ask once more to fix tool arguments if a corrected batch reveals a field error or a new tool ran after the first argument correction. The full proposal is revalidated against the source snapshots. Corrections and output expansion can incur charges and count toward the same six requests and evaluation budget. Hover over a round in **用量** to see the requested cap.

On the official OpenAI endpoint, GPT-5.2 Pro, GPT-5.4 Pro, GPT-5.5 Pro, GPT-5.3 Codex and their dated snapshots automatically use [Responses](https://developers.openai.com/api/docs/guides/migrate-to-responses/) with `store: false`. Chat, edits and inline completion share this selection. Other models and third-party endpoints keep their existing protocols. Auto skips recognized specialty endpoints. GPT Audio requires audio input or output, which the sidebar does not send.

Select **自动** at the top of the model menu to let CodeTwill choose a model locally for each task. It considers image input, task length, file count, code and reasoning requirements, structured output and reference prices. All rounds stay with one model on your current service. Select a named model to return to manual choice. Inline completion stays separate.

The picker shows input modalities, reasoning and tool support. It uses provider metadata first, with tested capability hints for known official OpenAI and DeepSeek models. An absent icon can mean the capability is unknown. The plugin sends text and images, including text excerpts from readable files. Open **用量** to inspect the chosen model, charge, request times and input cache hit rate.

OpenRouter distinguishes account-scoped results from a public fallback. Public entries are marked unverified and require manual selection. CodeTwill tries `/models/user` first and queries `/models` only if the account endpoint is unsupported (404, 405 or 501). New models appear on refresh without a paid probe. Provider policies can still deny an individual request. **更多 → 测试模型响应…** sends up to six optional synthetic prompts, which may incur charges. Test results never control visibility. OpenAI and DeepSeek use their own authenticated model lists. See the [360-task comparison](benchmarks/providers-36-v2/README.md).

## 0.5.0 development build

The [36-task DeepSeek comparison](benchmarks/deepseek-0.5.0/README.md) includes per-task reports for both plugin versions and reproduction commands.

The [48-task benchmark](benchmarks/agent-48-v3/README.md) compares four GPT-5.3 Codex reasoning levels with DeepSeek, Kimi and GLM. The optional `./scripts/eval.sh --suite engineering` runs 12 additional Java tasks. It compiles proposed changes and runs hidden tests in isolated macOS processes with networking disabled and no API credentials.

CodeTwill keeps the beginning of each multi-round request stable, skips overlapping source excerpts and weighs the cost of a model summary against local compression. Open **用量** below a reply to see cached and uncached input, hit rate and estimated savings on cached reads. Automatic inline completion can reuse the last matching suggestion for up to 60 seconds within the same project.

The routing controls from 0.5.0 moved into the model picker in 0.5.1.

## CodeTwill 0.4.2

CodeTwill can ask the same model once per task to correct a malformed search request, an unverified citation or an invalid edit response format. This request may incur charges and counts toward the existing round and evaluation budget limits. Unknown tools and unsafe edits remain blocked.

Edit follows Ask until you select a model or reasoning level in Edit. The two modes share a provider. Open **用量** below a response for per-round token usage, latency, tool calls and a manual OTLP JSON export. Ask and Edit now support Alibaba Cloud Model Studio (Beijing) and OpenRouter. Configure inline completion separately. OpenRouter requires a key for discovery. Both the plugin and the evaluator prefer the [key-specific model catalog](https://openrouter.ai/docs/api_reference/models). Select another model if a saved one is no longer listed. OpenRouter request costs take precedence over estimates. The plugin can use catalog prices or built-in reference rates for supported models. Costs show CNY for Model Studio and USD for other cloud services. Missing data leaves costs unknown. To override estimates, use **更多 → 自定义模型单价…**.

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
- **Paste files or screenshots** with Ctrl+V or ⌘V. Project text files join the existing context. External files require confirmation and are read-only. Click an image thumbnail to preview it, then send a question to a vision-capable model. A task can include up to four images. Images and external UTF-8 excerpts may be sent on each round of that task and are cleared on success. Paste them again to retry an older message.
- **Pasting into chat** can turn code copied from a project editor into a clickable reference such as `profile.py#12-18`, even after clearing the selection or switching tabs. Sending the prompt includes the selected snippet within the context budget. Editing the link detaches the selection. The usual active-file rules still apply.
- **Settings → Tools → CodeTwill** has separate switches for line references and basic text formatting. Basic formatting is on by default. Reply tables appear as grids and are sent as Markdown. Double-click a grid to edit its Markdown. Right-click in the composer to paste literal text once, with or without emphasis. Both match the active file label. The displayed link hides the directory. Requests and saved prompts keep project-relative paths to distinguish duplicate filenames.
- **编辑 (Edit)** proposes cross-file changes. Inspect the native diff, apply individual hunks or whole files, and confirm deletions separately. Verify changes with your own tests.
- **Package conventions** apply to inline completion and Edit. CodeTwill looks for Python peers in the same directory and checks Java and Kotlin package declarations within the module. It can include one short read-only example for completion and up to two per edit round. A peer needs its own file read before an edit can be proposed. Disable **智能筛选** in project privacy settings to omit these examples.
- **Inline completion** supports Java, Kotlin and Python. DeepSeek uses its native prefix/suffix API. For the official OpenAI service, recognized text models use Responses or Chat Completions to generate the missing code from the prefix and suffix. OpenRouter can use a text chat model for inline completion when the account catalog declares the required inputs, outputs and parameters. These requests can incur usage charges. A safe first line may appear while the rest is still streaming. Custom endpoints still require native prefix/suffix completion. Press Tab to accept a suggestion.
- **Accept one line** with ⌘→ on macOS or End on Windows and Linux. Repeat to insert more lines, press Tab to accept the rest, or press Esc to dismiss the rest. The completion tooltip and CodeTwill settings show the shortcuts from your active IDE keymap.
- **Inline reasoning** has its own selector for supported models. It starts at the lowest supported level. Changing the chat or edit level leaves inline preferences alone.
- **Context length** is a per-model token budget under Settings or the sidebar's More menu. The default is 32,768, including output space and an estimation margin. Set it within the provider's actual context window. CodeTwill trims old search results locally to make room for recent instructions and new evidence. It may ask the same model to update a summary of earlier turns once per task. This counts toward the six-request limit and can incur charges. Oversized summaries are replaced by local excerpts. The original transcript stays in local history and is used when it fits.
- **Completion length** is under **Settings → Tools → CodeTwill → 行内补全**. Set **Token 上限** to 1–4096 (default 512). With **按上下文自动调低** enabled, the plugin chooses 64, 128, 256 or 512 tokens based on nearby code and respects your ceiling. Uncheck it to use the same limit for every inline suggestion.

![Project chat in an isolated PyCharm sample](docs/screenshots/project-chat.png)

![Reviewing two proposed file changes](docs/screenshots/review-dark.png)

Screenshots show a synthetic project and simulated model replies in native PyCharm components. The plugin is free. Providers may charge for inference and apply their own data policies. CodeTwill sends no telemetry to the maintainer and uses no developer-operated model relay.

Release preparation checks the exact ZIP and JAR hashes against the [IDE verification record](benchmarks/release-1.0/ide-results.json) before using a signing key. Keep the actual SDK archive that passed the IDE tests. A rebuilt archive with the same version must be verified separately.

## Compatibility and support

Targets IntelliJ Platform 262–263. See the [1.0.0 local verification report](benchmarks/release-1.0/offline.md) for tested IDE builds and limitations. The [0.4.2 signing record](docs/verification.md) covers that older build only. The plugin ID remains `dev.luke.assistant`. Report bugs via [GitHub Issues](https://github.com/01Steve993/assistant-jetbrains/issues) without credentials, private code or chat logs. For private support, email [01Steve993](mailto:manmail9930@gmail.com).
