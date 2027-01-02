# CodeTwill Privacy Policy · 隐私政策

Effective December 26, 2026 · 2026 年 12 月 26 日生效

Addendum for 0.4.2 · 0.4.2 补充说明 · 2026-12-28

Local development changes through 1.1.0 · 本地候选版变动至 1.1.0

## English

**1.0.0 execution and project rules.** Ask and the built-in read-only MCP server cannot run commands. In Edit, you may approve the resolved program, arguments, directory and scope. For an eligible standard Python test on a copy, you may trust the identical invocation and snapshot during that open project session. Revoke it in the sidebar or close the project. Other commands, changed snapshots and runs in the working tree require individual approval. Saving affected changes in the working tree also requires confirmation. Restoring history does not replay a command.

The temporary copy can include allowed project files, unsaved text and the proposed changes. Files, reports and tool caches can remain locally after interruption. Use the sidebar to locate leftover copies. The process uses a reduced environment and your OS privileges. It may read files outside the copy, write to disk, access a network, run project scripts or incur charges. Project exclusions constrain CodeTwill's own access. They cannot confine an approved process. Only run code you trust.

The local results panel can show a limited, filtered output tail. Error categories, checked relative paths and line numbers can be shared with the configured model to correct failures. This feature does not attach the raw process log. Local history may include a status summary, outcome, test count, timing, exit code and local repair counts. It omits the raw command, full output and session grants from execution records. Anything you paste or the model writes in a reply may still enter conversation history. Project `AGENTS.md` content is opt-in per directory. Matching rules can accompany model requests and confer no permissions. See [execution details](verification-1.0.md#english).

**Auto and next edits in 1.1.** Task classification stays local. Selection uses separate historical development results for each service. A high-risk request can send validated context to one other eligible model under the same service and credential after consecutive qualifying errors and a correction attempt. An unmeasured backup is marked as such. A manual model stays fixed. Local history can contain model names, reasoning levels, routing and correction reasons, timing and cost. Your conversations do not train the bundled selector.

When code sharing, inline completion, project filtering and smart prediction are enabled, the IDE can send a signature, a caller fragment and candidate variable names to the configured completion service. This can happen while typing. Turn off smart prediction in Tools → CodeTwill to stop the extra requests. The local calendar day, dispatch count, known cost totals by currency and missing cost count are tracked per IDE configuration. Up to 20 extra requests per day are shared across projects, including dispatched requests cancelled later. Ordinary completions and chat have separate usage.

**External MCP and pending work.** The optional client contacts a loopback server you select. Its address can be saved in project preferences. An independent token is stored in PasswordSafe by project and URL. Disconnect revokes access. To delete the token, use the connection dialog. During an Edit task, selected tool definitions are shared with the model. Confirm the arguments before sending them to the server and the returned text before forwarding it to your model. Local tools may reach other systems or change files. Declining the result cannot reverse an invocation. Pending drafts and execution grants are not restored after restart. Sent instructions and a summary of interrupted work can remain in local history.

**0.5.3 OpenAI Responses.** For supported Pro and Codex models at the official OpenAI address, CodeTwill sends the selected context to `/v1/responses` with `store: false`. The IDE assembles the relevant history locally and does not send a previous response ID. Provider retention policies still apply.

**0.5.2 model discovery and Auto.** A catalog refresh sends no inference prompts. The IDE and evaluator no longer read or write the previous verification markers under `~/.codetwill/openrouter/`. Old markers may remain on disk. Optional OpenRouter response tests send a short synthetic prompt without project data to each of up to six models. The requested output limit is 48 tokens per model. Actual usage may exceed it and may be billed. Auto selects a model locally without a classifier request. The resolved model and routing status appear in local task history.

**0.5.0 caching and routing.** For each open project the IDE may retain the most recent inline request context, a credential fingerprint and the corresponding suggestion in memory until replacement or project disposal. Only matching automatic requests within 60 seconds can reuse it. Optional routing selects models within the configured service. Routing choices are stored in IDE settings. Local usage history may include cache counts and estimated savings. The provider controls prompt caching and retention.

**Who handles your information.** CodeTwill is maintained by 01Steve993. It runs in the IDE and sends requests directly to the inference endpoints you configure. The maintainer operates no inference relay and receives no project code, credentials, prompts, usage analytics or telemetry from the plugin. Providers may process network metadata, requests and responses under their own terms and retention policies, and may charge for usage. Check your provider and your organization's code-sharing rules before enabling the plugin.

**Setup and control.** Supplying an API key or selecting a provider can request a model list from the indicated endpoint. This uses the credential when required, without project code. Model discovery can also run when you open settings or the configured sidebar. Manual connection tests send synthetic examples. Sending project content requires explicit permission, including after upgrading from Assistant. Consent is IDE-wide, including new projects. Revoke it under Settings → Tools → CodeTwill, or restrict individual projects under CodeTwill · 项目隐私. Editing service addresses clears the consent checkbox. Revocation prevents new code requests but cannot recall data already sent.

**Project data.** With consent, inline completion can automatically send text before and after the caret, relative paths and related declarations or examples as you type. Chat and edit requests may include your question, selected text, the active file, pinned files, conversation history and summaries, and code discovered by local project searches. These may contain personal data, secrets or unsaved changes. The plugin does not upload the entire repository as a background task. File filters cannot detect every secret. To exclude a whole project, put an empty `.noai` in its root before enabling requests. Use `.aiignore`, `.gitignore` or project settings for more granular exclusions. Do not paste sensitive material in prompts.

**Same-package examples.** With smart selection enabled, a request may include relative paths and short snippets from allowed files you have not opened. Inline completion can send one style example and Edit can send up to two per round. Each snippet is capped at 12 lines and about 240 estimated tokens. Selection is local. It makes no extra model request. Disable **智能筛选** under project privacy to opt out. Edit can still search allowed files.

**Pasting.** When copying in an IDE editor, CodeTwill can attach a process-local reference to the document, version and selection offsets. The reference contains no extra source text or path. Pasting checks the original text or a matching active selection or unique snippet. When a permitted selection matches, the composer can display a filename and line numbers. The prompt and saved conversation include the project-relative path to distinguish files with the same name. Sending reads the selected snippet under the usual project rules. Other pasted text becomes part of the prompt and can appear in local history. Tables are sent as Markdown.

**Pasted files and images.** Pasting adds local attachments. Sending a question can transmit image pixels, text excerpts and file names to the selected provider on each round of the task. Project text files follow the existing context and edit rules. External files require confirmation and give project tools no additional access. Images are encoded locally as PNG. Images and external file contents are not saved as attachments in chat history. The prompt or model's reply can contain information from them. Remove sensitive material before sending.

**Automatic compression.** Only contiguous completed turns from the same mode and service address with permitted file paths are eligible. Long conversations may send older turns and the previous summary to the selected model for an update. This can add one billable request within the six-request task limit. Summaries are reused in memory for the same model. Oversized summaries are discarded in favor of local excerpts. Local history retains the original conversation. Search excerpts are shortened locally.

**Storage and deletion.** The IDE credential store manages API keys. Delete a key in settings for the corresponding endpoint. Model preferences are stored locally, and discovery results are cached in memory for 15 minutes. Chat history is unencrypted local JSON in the IDE system directory under `assistant/`. It can contain prompts, replies, relative paths, service addresses and embedded code. Delete conversations in the sidebar. Removing the plugin may leave local settings or history in place. Contact your model provider about data it has received.

**Updates and support.** If you subscribe to the GitHub update feed, the IDE contacts GitHub for metadata and downloads. Marketplace installations use the IDE's configured update source. These requests do not need your model credentials or chats. If you email support, the maintainer receives your email address and the information you choose to send to respond to your request. Avoid posting sensitive data in public issues. Contact [manmail9930@gmail.com](mailto:manmail9930@gmail.com) for privacy requests or questions.

**Changes in 0.4.2.** Local chat history also contains task timings, tool names, token counts, reasoning level, outcomes and reported or estimated costs where available. Manual rates and preferences stay in IDE settings. Model Studio and OpenRouter catalog requests can include price data. OpenRouter discovery sends the selected key to its authenticated model list endpoint, including in catalog-only evaluations. If the account endpoint returns HTTP 404, 405 or 501, the plugin requests the general catalog from the same OpenRouter host with the same key. OpenRouter may route inference to other providers according to your account and model settings. The optional OTLP JSON copy action places operational measurements on the clipboard without prompts, replies, credentials, source paths or tool arguments. There is no automatic trace upload. Clipboard managers may retain a copy.

The six-request limit includes up to two evidence-based corrections and an output-limit retry. These can resend authorized context and incur charges. A narrow edit search may include a complete small file within its excerpt budget. Local Java checks analyze fully inspected sources in memory without project dependencies, annotation processing or running generated code. Feedback may include a file ID, line number and diagnostic code. It excludes the rejected reply. Numeric output limits and issue categories are recorded in the trace.

The [read-only MCP service](mcp.md) is off by default. Starting it explicitly grants clients with a temporary token repeated access to allowed, saved project files and snippets via loopback. Clients may send results to other providers. Only connect trusted clients. Stop the service or close the project to invalidate the token. The separate [evaluation script](evaluation.md) uses a synthetic project, with simulated responses by default. A catalog-only lookup sends no prompts or code. Live inference sends synthetic tasks and project context to your chosen service and may incur charges for each model and repetition. The script uses a separate key entered in the terminal or provided through the process environment. It does not read the IDE credential store or include credentials, prompts or responses in reports. Executable grading of synthetic projects uses a separate macOS sandbox without network or model credentials. This isolation applies to the grader only. Temporary files can remain after an interrupted evaluation. Local reports contain model names, environment identifiers, measurements, costs and grades. Delete them from `build/eval/` when no longer needed.

## 中文

**1.0.0 执行与项目规则。** 问答和内置只读 MCP 服务不能运行命令。编辑中可核对并授权实际程序、参数、工作目录和范围。仅临时副本中的特定标准 Python 测试可在本项目打开期间记住同一调用和快照的授权，可通过更多菜单撤销。其他命令、快照变化及当前工程运行均需单独同意。在当前工程保存涉及的文档还需确认。恢复会话不会启动旧进程。

临时副本可包含允许的项目文件、未保存文本和提案。中断后可能遗留本地文件、报告或工具缓存，可通过侧栏定位残留副本。进程仅继承精简的运行环境，但依然拥有本机用户权限，可以读取副本以外的文件、修改磁盘、访问网络或运行项目脚本，可能产生费用。项目排除规则约束插件自身读取，无法限制已授权程序。请仅运行可信代码。

本地结果页可显示经筛选和截断的输出。纠错可能把错误类别、已核对的项目相对路径和行号发送给模型，执行功能不直接附带原始进程日志。历史可记录进度摘要、结果、测试数、耗时、退出码和本地修正次数。验证记录不持久化完整命令、原始输出或会话授权。自行粘贴的内容和模型回复仍可能出现在历史中。项目 `AGENTS.md` 按目录预览并选择启用，匹配的规则可随任务发给模型，不能授予权限。详见[运行与审阅](verification-1.0.md)。

**1.1 自动选模与下一处预测。** 本地分类使用各家独立的历史开发卷统计。高风险任务在原模型纠正后连续出现符合条件的错误，可向同一服务和凭据下另一个合格模型发送已核验的上下文，最多切换一次。未经实测的备选会标注。手选模型保持固定。历史可包含模型名、思考档位、选模与纠错原因、耗时和费用。个人会话不会用于训练随包策略。

已允许发送代码并开启行内补全、项目智能筛选及预测时，输入过程中可能把签名、调用片段和候选变量名发送给配置的补全服务。可在「工具 → CodeTwill」关闭智能预测。每个 IDE 配置按本地自然日记录派发次数、各币种已知费用与未知费用次数，项目间共享每天最多 20 次额外预测。已发出后取消也计入次数。普通补全和聊天不受这个次数上限约束。

**外部 MCP 与待办任务。** 可选客户端仅连接你指定的本机回环服务。服务地址可以保存在项目偏好中，独立令牌按项目和地址存入 PasswordSafe。断开撤销授权，删除令牌请用连接窗口的「移除令牌」。编辑任务会向模型发送选中的工具定义。向外部服务发送参数前需确认，将返回文本交给模型前再次确认。工具可能修改文件或访问其他系统，拒绝转发无法撤销已执行的调用。待发草稿与执行授权不随重启恢复。已发送的要求和中断进度摘要可保留在本地历史。

**0.5.3 OpenAI Responses。** 在 OpenAI 官方地址使用适配的 Pro 和 Codex 型号时，插件将筛选后的上下文发送到 `/v1/responses`，明确设置 `store: false`。对话历史由插件在本机组织，不使用上一轮响应 ID 串联服务端会话。数据保留仍受服务商政策约束。

**0.5.2 模型目录与自动选择。** 刷新目录不发送推理消息。插件和评测程序不再读写旧版本在 `~/.codetwill/openrouter/` 保存的验证标记，旧文件可能仍留在磁盘。手动短测会向最多 6 个 OpenRouter 模型各发送一次不含项目内容的合成消息。请求的输出上限为 48 Token，实际用量可能超出并产生费用。自动模式在本机选模型，不额外发送分类请求。本地任务历史记录实际使用的模型和选择方式。

**0.5.0 缓存与路由。** 每个打开的项目在内存中可保留最近一次行内补全的请求片段、凭据指纹和建议，直到被下一条替换或项目释放。只有 60 秒内匹配的自动补全可以复用。可选的智能路由在同一服务内切换模型，偏好保存在 IDE 设置中。本地任务用量可包含缓存计数和预计节省。服务端提示词缓存及留存规则由模型服务商决定。

CodeTwill 由 01Steve993 维护。插件直连你选择的模型服务，不经过开发者的服务器，也不向开发者发送项目、密钥、对话或遥测。模型服务可能处理网络信息、请求和响应，费用和保留期限以服务商规则为准。请先确认项目允许使用所选服务。

首次使用及从 Assistant 升级时，需要明确授权才会发送项目内容。在「设置 → 工具 → CodeTwill」可撤回授权。更改服务地址会清除勾选状态。撤回仅阻止后续代码请求，无法撤回已发送的信息。首次输入密钥及手动连接测试的行为见下文。

如需隐私帮助，请联系 [manmail9930@gmail.com](mailto:manmail9930@gmail.com)。维护者会收到你主动提供的邮箱和来信内容以处理问题。公开反馈请勿附带密钥或私有代码。

## 发送条件

订阅 GitHub 更新源后，IDE 检查更新时会访问 GitHub 获取插件清单，下载更新时会访问 GitHub 的发布文件服务。此流程由 IDE 管理，不使用模型 API Key 或聊天内容。

模型配置面向整个 IDE。尚未应用配置时不触发自动补全。授权后，新打开的项目默认允许请求。可以在「CodeTwill · 项目隐私」中按项目关闭，或在项目根目录创建空的 `.noai`。设置页的两项连通性测试只用合成内容，独立于项目。

自动补全只使用本项目本地内容根内的允许文件。当前文档取光标附近片段，智能筛选额外带入部分声明、调用行及相对文件名。不会把项目根目录的绝对路径作为元数据发送。内容本身仍可能包含路径、业务信息或硬编码密钥。路径过滤无法替代代码审查或秘密扫描。

开启「智能筛选」时，补全和编辑也可能发送未打开的同包文件片段及相对路径。每次补全最多一段，编辑每轮最多两段，每段最多 12 行、约 240 个估算 token。筛选在本机完成，沿用项目排除规则。示例随已有请求发送，会计入输入用量。关闭后不再自动添加风格示例，编辑仍可检索允许的文件。

问答和编辑在发送或重试时会自动附加当前编辑器中符合隐私规则的文本文件片段，即使问题没有提及该文件。仅切换编辑器不会触发聊天请求。自动附加限于已加载的本地项目文本，文件最多 800,000 字节，文档最多 200,000 个字符。默认从第一行读取，最多 200 行，并受上下文预算限制。手动添加同一文件的选区将替代本轮自动片段，后续模型仍可按需检索允许的其他片段。

问答和编辑均可根据需要从项目中查找文件、搜索文本、查找符号声明和引用、读取部分行。工具只在本机运行，反馈给当前模型的结果可能包含项目相对路径、行号、未保存代码、声明和调用片段。手动添加的选区和文件优先提供给模型，附件也可能成为编辑目标。单个提案最多涉及 12 个文件，最多调用模型 6 轮，每轮按模型的上下文预算组织输入和输出。多轮会重复发送上下文并可能分别计费。

问答只读。编辑时自动检索获得的文件标识仅在本轮有效，文本修改依赖已读取的原文范围。创建、重命名、移动和删除需要审阅，删除额外确认。未明确采纳的提案不会写入。每轮请求和实际应用时均复查隐私规则。执行授权与代码采纳分别确认。

模型选择器在用户输入密钥后、或打开已配置的侧栏与设置时请求服务商的模型列表。仅发送该地址所需的认证信息，不附带项目代码。成功列表在本机内存缓存 15 分钟。不会轮询所有模型发起计费生成测试。模型的“未验证”标记表示无法从元数据判断前后缀补全能力。

上下文仅续传相同模式和服务地址下连续、完整且仍符合路径检查的消息。长会话可能向所选模型发送较早的对话和上次摘要来更新摘要，计入每次任务 6 轮上限并可能产生费用。每个任务至多一次摘要请求。摘要只在内存中供同一模型复用。摘要过长时改用本地摘录，本地历史保留原文。检索片段在本机精简。停用不会撤回已发出的数据。

在 IDE 内复制代码时，插件可以附加仅限进程内使用的文档弱引用、版本和选区位置，不附加文件路径或额外代码。粘贴时会在本机校验来源和原文，缺少来源时可匹配当前选区或唯一代码片段。内容相同且允许引用时，输入框显示文件名和行号。发送时按选区规则读取代码，问题和本地历史中保留项目相对路径以区分同名文件。其他粘贴内容按问题原文处理，无法可靠识别来源，可能保存在本地历史中。表格按 Markdown 文本发送，字体和颜色仅在本地显示。请勿粘贴敏感信息。

粘贴文件或截图只在本机准备附件。发送问题后，当前服务商可能在任务的每轮请求中收到图片像素、文本片段和文件名。项目文本文件沿用上下文和编辑规则。项目外文件需确认，工具不能读取项目外目录。图片在本地转为 PNG。图片和外部文件原文不会作为附件写入历史，问题或模型回答中可能包含相关信息。请在发送前移除敏感内容。

## 0.4.2 新增的数据处理

- 每项任务最多调用模型 6 轮，其中可包含最多两次有依据的纠错和一次扩大输出上限后的重试。相关请求均可能重发已授权的上下文并产生费用。窄范围检索可在片段预算内提供完整小文件。Java 静态检查在内存中分析已完整读取的源码，不加载项目依赖、运行注解处理器或执行候选代码。纠正指令可能包含文件标识、行号和诊断代码，不包含被拒绝的回复原文。追踪记录增加输出上限和校验类别。
- 本地明文会话记录增加任务时间、思考档位、工具名、调用次数、停止原因、可用的 Token 用量、服务商返回的请求费用或预估费用。手动单价和分模式偏好保存在 IDE 设置中。百炼和 OpenRouter 的模型目录可包含单价。OpenRouter 在 IDE 和评测入口查询目录时均需向官方账号目录接口发送所选密钥。仅在账号目录接口返回 HTTP 404、405 或 501 时，用同一密钥向同一 OpenRouter 主机查询通用目录。使用 OpenRouter 时，请求可能根据所选模型和账户配置转发给其他推理服务。点击「复制 OTLP JSON」会将任务时间和运行指标写入剪贴板，内容不含问题、回复、密钥、文件路径、搜索词或工具参数。插件不会自动上传追踪记录。剪贴板管理器可能保留副本。
- [只读 MCP 服务](mcp.md)默认关闭。手动开启后，持有临时令牌的本机客户端可多次检索该项目中允许访问且已保存的文件。项目隐私规则继续生效。客户端可能将结果发送到外部服务，请仅连接受信任的客户端。停止服务或关闭项目会使令牌失效。
- [评测脚本](evaluation.md)使用隔离的 IDE 配置和合成项目，默认本地回放。「只查模型和价格」只请求目录，不发送代码和提示词。选择真实评测时，脚本按模型和重复次数将合成任务与相关代码发送到指定服务，可能产生费用。密钥在终端隐藏输入或由进程环境提供，传入评测子进程，不读取日常 IDE 的凭证库。报告保存在 `build/eval/`，记录模型、环境标识、判分、用量和费用，不保存密钥、提示词或模型原文。可直接删除报告。
- 工程、上下文和路由评测会在隔离目录暂存合成项目的候选修改。可执行判分使用禁止联网、无模型密钥的 macOS 沙箱，按题目编译或运行隐藏测试。正常退出后清理临时文件。外部判分和 IDE 内手动授权的命令使用不同环境，日常项目不会参与判分。

## 文件规则

1. 项目外文件、未落盘的新文件、软链接、非项目内容、二进制文件不参与自动提取。磁盘上已存在文件的未保存编辑可以参加。
2. 含 `.noai` 的目录及其子目录停止提供文件。项目根的 `.noai` 也阻止不带附件的聊天。
3. 内置排除包含 `.env*`、`local.properties`、`gradle.properties`、`google-services.json`、常见私钥、密码、凭证文件、`.git`、`.idea`、`build`、`target`、虚拟环境和依赖目录。
4. 从项目根到文件目录逐层读取 `.aiignore` 和 `.gitignore`。项目设置可增加以根目录为基准的规则。支持常用的星号、双星号、问号、字符组、根路径和目录匹配。采用只排除策略，忽略反向的 ! 规则。不保证覆盖全部 Git 转义语法。

以下是可放在项目根的 `.aiignore` 示例。

```gitignore
/internal/**
**/generated/**
*.local.json
**/production/**
```

## 留存

思考深度按服务地址和模型 ID 保存。接收流式响应时只将正文用作回答，独立的 `reasoning_content` 字段不会写入历史。首轮通过同一模型请求提炼短标题，旧记录在本地按模式拆分，不上传历史来生成标题。

- 密钥使用 IDE 凭证库，具体保存方式由系统和 IDE 设置决定。切换地址不会把之前的密钥发送给新地址。要删除旧地址的凭证，请先切回旧地址。
- 对话以项目 locationHash 分隔，保存在 IDE system 下的 `assistant/` 目录。记录包含标题、问题、回答、模型、服务地址、引用相对路径和状态。不会独立另存引用文件的全文。删除历史不会影响已经发送到模型服务的内容。关闭插件也不会自动清除历史。
- 取消请求会停止本地接收，模型服务可能已经收到输入并计费。日志不主动写入密钥、原始请求或模型回答。服务商的保留策略由用户选用的服务决定。
