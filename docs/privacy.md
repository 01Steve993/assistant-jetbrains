# CodeTwill Privacy Policy · 隐私政策

Effective December 26, 2026 · 2026 年 12 月 26 日生效

Addendum for 0.4.2 · 0.4.2 补充说明 · 2026-12-28

Local development changes for 0.4.8 · 0.4.8 本地开发版变动

## English

**Who handles your information.** CodeTwill is maintained by 01Steve993. It runs in the IDE and sends requests directly to the inference endpoints you configure. The maintainer operates no inference relay and receives no project code, credentials, prompts, usage analytics or telemetry from the plugin. Providers may process network metadata, requests and responses under their own terms and retention policies, and may charge for usage. Check your provider and your organization's code-sharing rules before enabling the plugin.

**Setup and control.** Supplying an API key or selecting a provider can request a model list from the indicated endpoint. This uses the credential when required, without project code. Model discovery can also run when you open settings or the configured sidebar. Manual connection tests send synthetic examples. Sending project content requires explicit permission, including after upgrading from Assistant. Consent is IDE-wide, including new projects. Revoke it under Settings → Tools → CodeTwill, or restrict individual projects under CodeTwill · 项目隐私. Editing service addresses clears the consent checkbox. Revocation prevents new code requests but cannot recall data already sent.

**Project data.** With consent, inline completion can automatically send text before and after the caret, relative paths and related declarations or examples as you type. Chat and edit requests may include your question, selected text, the active file, pinned files, conversation history and summaries, and code discovered by local project searches. These may contain personal data, secrets or unsaved changes. The plugin does not upload the entire repository as a background task. File filters cannot detect every secret. To exclude a whole project, put an empty `.noai` in its root before enabling requests. Use `.aiignore`, `.gitignore` or project settings for more granular exclusions. Do not paste sensitive material in prompts.

**Pasting.** When copying in an IDE editor, CodeTwill can attach a process-local reference to the document, version and selection offsets. The reference contains no extra source text or path. Pasting checks the original text or a matching active selection or unique snippet. When a permitted selection matches, the composer can display a filename and line numbers. The prompt and saved conversation include the project-relative path to distinguish files with the same name. Sending reads the selected snippet under the usual project rules. Other pasted text becomes part of the prompt and can appear in local history. Tables are sent as Markdown.

**Automatic compression.** Only contiguous completed turns from the same mode and service address with permitted file paths are eligible. Long conversations may send older turns and the previous summary to the selected model for an update. This can add one billable request within the six-request task limit. Summaries are reused in memory for the same model. Oversized summaries are discarded in favor of local excerpts. Local history retains the original conversation. Search excerpts are shortened locally.

**Storage and deletion.** The IDE credential store manages API keys. Delete a key in settings for the corresponding endpoint. Model preferences are stored locally, and discovery results are cached in memory for 15 minutes. Chat history is unencrypted local JSON in the IDE system directory under `assistant/`. It can contain prompts, replies, relative paths, service addresses and embedded code. Delete conversations in the sidebar. Removing the plugin may leave local settings or history in place. Contact your model provider about data it has received.

**Updates and support.** If you subscribe to the GitHub update feed, the IDE contacts GitHub for metadata and downloads. Marketplace installations use the IDE's configured update source. These requests do not need your model credentials or chats. If you email support, the maintainer receives your email address and the information you choose to send to respond to your request. Avoid posting sensitive data in public issues. Contact [manmail9930@gmail.com](mailto:manmail9930@gmail.com) for privacy requests or questions.

**Changes in 0.4.2.** Local chat history also contains task timings, tool names, token counts, reasoning level, outcomes and reported or estimated costs where available. Manual rates and preferences stay in IDE settings. Model Studio and OpenRouter catalog requests can include price data. OpenRouter discovery sends the selected key to its authenticated model list endpoint, including in catalog-only evaluations. There is no fallback to public listings. OpenRouter may route inference to other providers according to your account and model settings. The optional OTLP JSON copy action places operational measurements on the clipboard without prompts, replies, credentials, source paths or tool arguments. There is no automatic trace upload. Clipboard managers may retain a copy.

Within the existing round limit the same model may receive one correction request with the authorized task context. This may incur charges. Only the validation category is added to the trace. The rejected response is not included in the correction instruction.

The [read-only MCP service](mcp.md) is off by default. Starting it explicitly grants clients with a temporary token repeated access to allowed, saved project files and snippets via loopback. Clients may send results to other providers. Only connect trusted clients. Stop the service or close the project to invalidate the token. The separate [evaluation script](evaluation.md) uses a synthetic project, with simulated responses by default. A catalog-only lookup sends no prompts or code. Live inference sends synthetic tasks and project context to your chosen service and may incur charges for each model and repetition. The script uses a separate key entered in the terminal or provided through the process environment. It does not read the IDE credential store or include credentials, prompts or responses in reports. Local reports contain model names, environment identifiers, measurements, costs and grades. Delete them from `build/eval/` when no longer needed.

## 中文

CodeTwill 由 01Steve993 维护。插件直连你选择的模型服务，不经过开发者的服务器，也不向开发者发送项目、密钥、对话或遥测。模型服务可能处理网络信息、请求和响应，费用和保留期限以服务商规则为准。请先确认项目允许使用所选服务。

首次使用及从 Assistant 升级时，需要明确授权才会发送项目内容。在「设置 → 工具 → CodeTwill」可撤回授权。更改服务地址会清除勾选状态。撤回仅阻止后续代码请求，无法撤回已发送的信息。首次输入密钥及手动连接测试的行为见下文。

如需隐私帮助，请联系 [manmail9930@gmail.com](mailto:manmail9930@gmail.com)。维护者会收到你主动提供的邮箱和来信内容以处理问题。公开反馈请勿附带密钥或私有代码。

## 发送条件

订阅 GitHub 更新源后，IDE 检查更新时会访问 GitHub 获取插件清单，下载更新时会访问 GitHub 的发布文件服务。此流程由 IDE 管理，不使用模型 API Key 或聊天内容。

模型配置面向整个 IDE。尚未应用配置时不触发自动补全。授权后，新打开的项目默认允许请求。可以在「CodeTwill · 项目隐私」中按项目关闭，或在项目根目录创建空的 `.noai`。设置页的两项连通性测试只用合成内容，独立于项目。

自动补全只使用本项目本地内容根内的允许文件。当前文档取光标附近片段，智能筛选额外带入部分声明、调用行及相对文件名。不会把项目根目录的绝对路径作为元数据发送。内容本身仍可能包含路径、业务信息或硬编码密钥。路径过滤无法替代代码审查或秘密扫描。

问答和编辑在发送或重试时会自动附加当前编辑器中符合隐私规则的文本文件片段，即使问题没有提及该文件。仅切换编辑器不会触发聊天请求。自动附加限于已加载的本地项目文本，文件最多 800,000 字节，文档最多 200,000 个字符。默认从第一行读取，最多 200 行，并受上下文预算限制。手动添加同一文件的选区将替代本轮自动片段，后续模型仍可按需检索允许的其他片段。

问答和编辑均可根据需要从项目中查找文件、搜索文本、查找符号声明和引用、读取部分行。工具只在本机运行，反馈给当前模型的结果可能包含项目相对路径、行号、未保存代码、声明和调用片段。手动添加的选区和文件优先提供给模型，附件也可能成为编辑目标。单个提案最多涉及 12 个文件，最多调用模型 6 轮，每轮按模型的上下文预算组织输入和输出。多轮会重复发送上下文并可能分别计费。

问答只读。编辑时自动检索获得的文件标识仅在本轮有效，文本修改依赖已读取的原文范围。创建、重命名、移动和删除需要审阅，删除额外确认。未明确采纳的提案不会写入。每轮请求和实际应用时均复查隐私规则。不运行终端命令。

模型选择器在用户输入密钥后、或打开已配置的侧栏与设置时请求服务商的模型列表。仅发送该地址所需的认证信息，不附带项目代码。成功列表在本机内存缓存 15 分钟。不会轮询所有模型发起计费生成测试。模型的“未验证”标记表示无法从元数据判断前后缀补全能力。

上下文仅续传相同模式和服务地址下连续、完整且仍符合路径检查的消息。长会话可能向所选模型发送较早的对话和上次摘要来更新摘要，计入每次任务 6 轮上限并可能产生费用。每个任务至多一次摘要请求。摘要只在内存中供同一模型复用。摘要过长时改用本地摘录，本地历史保留原文。检索片段在本机精简。停用不会撤回已发出的数据。

在 IDE 内复制代码时，插件可以附加仅限进程内使用的文档弱引用、版本和选区位置，不附加文件路径或额外代码。粘贴时会在本机校验来源和原文，缺少来源时可匹配当前选区或唯一代码片段。内容相同且允许引用时，输入框显示文件名和行号。发送时按选区规则读取代码，问题和本地历史中保留项目相对路径以区分同名文件。其他粘贴内容按问题原文处理，无法可靠识别来源，可能保存在本地历史中。表格按 Markdown 文本发送，字体和颜色仅在本地显示。请勿粘贴敏感信息。

## 0.4.2 新增的数据处理

- 在原有轮次上限内，插件可以使用已授权的任务上下文，请当前模型纠正一次回复，可能产生费用。追踪记录只增加校验失败的类别，纠正指令不包含被拒绝的回复原文。
- 本地明文会话记录增加任务时间、思考档位、工具名、调用次数、停止原因、可用的 Token 用量、服务商返回的请求费用或预估费用。手动单价和分模式偏好保存在 IDE 设置中。百炼和 OpenRouter 的模型目录可包含单价。OpenRouter 在 IDE 和评测入口查询目录时均需向官方账号目录接口发送所选密钥。目录不可用时不请求公共列表。使用 OpenRouter 时，请求可能根据所选模型和账户配置转发给其他推理服务。点击「复制 OTLP JSON」会将任务时间和运行指标写入剪贴板，内容不含问题、回复、密钥、文件路径、搜索词或工具参数。插件不会自动上传追踪记录。剪贴板管理器可能保留副本。
- [只读 MCP 服务](mcp.md)默认关闭。手动开启后，持有临时令牌的本机客户端可多次检索该项目中允许访问且已保存的文件。项目隐私规则继续生效。客户端可能将结果发送到外部服务，请仅连接受信任的客户端。停止服务或关闭项目会使令牌失效。
- [评测脚本](evaluation.md)使用隔离的 IDE 配置和合成项目，默认本地回放。「只查模型和价格」只请求目录，不发送代码和提示词。选择真实评测时，脚本按模型和重复次数将合成任务与相关代码发送到指定服务，可能产生费用。密钥在终端隐藏输入或由进程环境提供，传入评测子进程，不读取日常 IDE 的凭证库。报告保存在 `build/eval/`，记录模型、环境标识、判分、用量和费用，不保存密钥、提示词或模型原文。可直接删除报告。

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
