# CodeTwill

[English](README.en.md) · [下载签名安装包](https://github.com/01Steve993/assistant-jetbrains/releases/latest) · [反馈问题](https://github.com/01Steve993/assistant-jetbrains/issues) · [MIT 许可](LICENSE)

面向 JetBrains 系列 IDE 的通用编程助手。原生 Kotlin 插件，提供工程上下文补全、流式聊天和跨文件代码审阅。聊天与补全可以独立选择模型。默认直连 DeepSeek，填一次密钥即可使用。无需额外运行代理或索引服务。

**1.1.0 本地候选版** 在修改方法签名后提示相关调用点，支持边生成边补充需求、分模块验证 Gradle 工程，也能在编辑中按次授权本机 MCP 工具。问答仍然只读。参阅[操作与限制](docs/upgrade-1.1.md)、[运行与审阅说明](docs/verification-1.0.md)和[本地验收记录](benchmarks/release-1.1/README.md)。商店和 GitHub 发布版本可能不同。

自动选模按任务类型、通过率、稳定性与成本选择模型和思考档位。[1.1 三服务分段实测](benchmarks/release-1.1/live/README.md)沿用 72 道题，每组 216 次作答。自动路由相对固定模型，DeepSeek 直连多通过 8 次，OpenRouter 多通过 5 次，OpenAI 直连少通过 9 次。DeepSeek 固定组有 1 份客户端超限，按失败计入，费用未知。实测后已[离线修复](benchmarks/release-1.1/stream-fix.md)。

[1.0 原版对照](benchmarks/release-1.0/results.md)之后的[增量复测](benchmarks/routing-1.0/README.md)沿用原题，72 项各三次，自动模式三次全过的任务从 39 项升至 57 项，固定 Kimi 为 60 项。修复引用后，[复测 15 道失分题](benchmarks/routing-1.0/recheck/README.md)时自动模式通过 38/45，固定 Kimi 同题历史成绩为 27/45。该次只重跑自动模式，缺少同版本的独立对照。

支持百炼（北京）和 OpenRouter、自动计价、问答和编辑单独选模型，以及可选的[只读 MCP 服务](docs/mcp.md)。[回归集](docs/evaluation.md)覆盖 36 道基础题、12 道可执行工程题和 16 道上下文题，另有 [72 项独立任务](benchmarks/release-1.0/cases.md)用于对照验收。

支持 IntelliJ Platform 262、263。Android Studio、IntelliJ IDEA 和 PyCharm 已通过 Plugin Verifier 二进制兼容性检查。项目独立开发，未获 JetBrains 或任何模型厂商官方背书。[1.0.0 本机验证](benchmarks/release-1.0/offline.md) · [0.4.2 签名验证](docs/verification.md) · [隐私说明](docs/privacy.md)

原 Assistant 用户升级后，插件 ID、历史、模型和凭证均沿用。首次升级请到「设置 → 工具 → CodeTwill」确认目标服务，勾选发送授权并应用。未授权时暂停问答、编辑请求及自动补全。改变服务地址需要重新授权。

![在 PyCharm 中追踪注册流程](docs/screenshots/project-chat.png)

## 安装和启用

1. 在「设置 → 插件 → Marketplace」搜索 [CodeTwill](https://plugins.jetbrains.com/plugin/37790-codetwill)，核对作者为 01Steve993。商店版本以审核进度为准。也可以下载 [codetwill-0.4.2.zip](https://github.com/01Steve993/assistant-jetbrains/releases/download/v0.4.2/codetwill-0.4.2.zip)，选择「从磁盘安装插件」并按提示重启，或订阅 [GitHub 更新源](#github-更新源)。升级沿用已有配置和凭证库。
2. 首次打开右侧 **CodeTwill**，选择服务，输入 API Key，获取模型后点「同意并启用 CodeTwill」。DeepSeek 使用官方地址。Ollama 需先配置运行中的模型服务。
3. 从侧栏的模型下拉框选择对话与编辑模型，展开后键入名称搜索。更多菜单可刷新模型、查看补全状态和删除会话。「设置 → 工具 → CodeTwill」可独立配置两类模型，除 OpenRouter 外，列表不可用时可点「高级…」手动指定模型 ID。
4. 启用后自动补全和项目问答可能将相关代码发送给所选服务。敏感项目可预先放置 `.noai`，或在「设置 → 工具 → CodeTwill · 项目隐私」关闭请求、配置排除范围。

## 选择模型与思考深度

在输入区底部先选对话模型，再用右侧的下拉框选择思考深度。框内只显示当前档位，例如「低」或「高」。设置按服务地址和模型保存。发送时锁定整次任务的档位。生成中修改会在下次发送或重试时生效。行内补全不受影响。

编辑模式默认沿用问答配置。在「编辑」中选模型或思考深度，即可为同一服务固定编辑模型。在单独设置编辑深度前，沿用该模型的问答深度。例如用较快的模型问答，编辑时改用推理模型。要恢复跟随，切换到「编辑」后选择「更多 → 编辑沿用问答模型与思考深度」。

| 服务或模型 | 可选档位 |
| --- | --- |
| DeepSeek Flash、V4 Pro | 关（沿用原设置行为）、低、高、最大 |
| GPT-6.3 Astra | 默认、低、中、高、超高 |
| GPT-5.4、GPT-5.5 | 默认、关、低、中、高、超高 |
| GPT-5.2 Pro、GPT-5.4 Pro、GPT-5.5 Pro（OpenAI 直连） | 默认、中、高、超高 |
| GPT-5.3 Codex（OpenAI 直连） | 默认、低、中、高、超高 |
| OpenRouter | 默认及账号目录为该模型声明的档位。问答、编辑可独立保存，切换后下次发送生效 |
| 未识别的模型、Ollama | 沿用服务默认值，控件禁用 |

「默认」省略强度参数，由模型决定。高档位可能增加等待时间和费用。侧栏按任务、推理档位和可用上下文分配输出预算，推理也会占用输出额度。参考 [DeepSeek 思考模式](https://api-docs.deepseek.com/zh-cn/guides/thinking_mode/) 和 [OpenAI 推理指南](https://developers.openai.com/api/docs/guides/reasoning)。使用 OpenAI 官方地址时，[GPT-5.2 Pro](https://developers.openai.com/api/docs/models/gpt-5.2-pro)、[GPT-5.4 Pro](https://developers.openai.com/api/docs/models/gpt-5.4-pro)、[GPT-5.5 Pro](https://developers.openai.com/api/docs/models/gpt-5.5-pro) 和 [GPT-5.3 Codex](https://developers.openai.com/api/docs/models/gpt-5.3-codex) 及其日期快照自动走 [Responses API](https://developers.openai.com/api/docs/guides/migrate-to-responses/)，不用修改服务地址或重新配置密钥。其他 OpenAI 型号的聊天、OpenRouter 和自定义兼容服务继续使用 Chat Completions。认证失败、限流或断流时不会自动切换接口或重发请求。

## 自动选模型与能力标注

[第五轮延迟升级实测](benchmarks/routing-v6/README.md)复用 49 份首次失败记录，每份续跑 3 次。原模型纠错、直接升级和延迟升级分别通过 139、126、138 次。主卷三组均通过 415/432 次，延迟组比直接组节省 34.65%。仅有一次真正的延迟换模，尚无证据表明它比原模型自行纠错更好。

[第四轮路由及自动升级实测](benchmarks/routing-v5/README.md)在另 72 道新题上比较升级开关。新版两种自动策略均通过 196/216 次。保留首选模型纠错时，三次全过 60 题，每次成功成本为固定 Kimi 最大档的 19.49%。允许换模时，三次全过 57 题，每次成功成本升至 Kimi 的 35.78%。18 题专项中实际换模 41 次，两组均通过 177/216 次，允许换模多花 117.42%。未将校准数据写入插件。

[第三轮路由对照](benchmarks/routing-v4/README.md)在同一套 72 道新题上实测两个插件版本，每题各跑三次。修复重构识别和 Kotlin 模板调用检索后，实验自动策略的通过率从 81.48% 提高到 92.13%，每次成功成本比旧版高 25.85%。固定 Kimi 最大档通过率为 95.83%。新版自动每次成功花费为 Kimi 的 18.24%，三次全过的题数为 58 对 67。插件未内置实验校准数据。

[第二轮路由对照](benchmarks/routing-v3/README.md)在 72 道新题上比较同批 8 组策略。允许升级时，新版相对上版通过率从 85.19% 升至 87.04%，每次成功成本下降 35.39%。通过率差的区间仍包含下降的可能，新版没有实际触发换模。该次实验包未内置校准数据。

[OpenRouter 三模型与自动路由评测](benchmarks/routing-v2/README.md)覆盖 12 个模型与思考档位组合、3,888 次作答。独立封存卷中，提高通过率的新策略未达到节费门槛，当时的插件未启用这批校准数据和自动换模。[此前的默认档实测](benchmarks/routing-v1/README.md)保留作历史对照。

侧栏模型列表首项是「自动」。选定具体模型就会固定使用它。编辑模式沿用问答设置，直到你在编辑模式单独选择。行内补全继续独立配置。

- 选择「自动」后，每次发送先在本机评估任务风险。只在当前 API 服务的目录中选模型，按接口、图片能力、上下文长度和输出空间筛选。没有合格候选时提示原因。分类不调用模型，也不切换账号。
- 低风险问题优先考虑成功成本。查找一般调用方属于中风险。遇到方法引用、局部导入、公开接口变更、支付或并发逻辑等高风险任务，优先考虑正确率及复测稳定性。长日志会增加上下文需求，长度本身不会把解释任务判成高风险。
- 对同一服务、模型、思考档位和任务类别，只有完整且可比的开发卷数据才参与排序。1.1 分开使用 DeepSeek、OpenAI 直连和 OpenRouter 的开发卷统计，直连不会套用聚合平台的结果。普通问答、图片或缺少可比数据时按能力和参考价格选择。新模型仍可手动指定。
- OpenAI 官方直连和 DeepSeek 直连也支持同服务换模。尚无直连校准数据时，「用量」会标出「直连规则」和可选的纠错模型。普通问答、图片、固定模型和第三方自定义地址不启用这条换模规则。模型下拉菜单隐藏了遮挡能力图标的滚动条，仍可滚动或用键盘选择。
- 有合格候选的高风险任务采用延迟升级。首次校验失败时先由原模型纠错，同类校验错误复现，或纠错的下一轮又出现另一种符合换模条件的错误时，才考虑换模。每个任务最多切换一次，最多六轮。已展示正文、收到网络或鉴权错误、越权提案、用户取消时均不会切换。手选模型保持不变。
- 在回答下方点「用量」，可以查看决策理由、各轮的实际模型、思考档位、费用来源、首个 Token 和首段正文延迟。费用缺失会单独标出。详见[路由评测与验收](docs/routing.md)。
- 选项右侧用小图标标出图片、音频、视频、文件、推理和工具调用。优先看服务声明，缺失时只对核实过的官方 OpenAI 和 DeepSeek 型号补充标注。未标注的能力可能尚未确认。插件发送文字和图片，外部文本文件会转成摘录。
- 自动模式会跳过已识别的语音、专用补丁、实体提取、摘要、翻译、仅工具调用和联网研究型号。手动目录保留这些选项并标注用途。GPT Audio 需要音频输入或输出，当前侧栏不发送语音。
- OpenRouter 目录区分账号可见、实际调用与公开回退。优先查询 [`/models/user`](https://openrouter.ai/docs/api_reference/models)，遇到接口不支持（404、405、501）才向同一服务查询 `/models`。认证失败、限流、临时故障和空目录都会单独提示。仅公开目录可用时标明权限未核实，需要手选模型。自动选模、下一处额外推断和批量验收不会把公共目录作为权限证据。新模型无需先做付费测试。
- OpenAI 和 DeepSeek 直连读取各自的 `/models`。OpenAI 返回的目录可能包含专用模型。目录缓存 15 分钟，手动刷新不发起推理。实际调用受接口、额度和账号政策影响。OpenRouter 可通过「更多 → 测试模型响应…」或设置里的「短测…」主动试用最多 6 个模型，可能计费，结果不改变列表。

[48 题实测](benchmarks/agent-48-v3/README.md)对比 GPT-5.3 Codex 四档推理强度、DeepSeek、Kimi 和 GLM，包含工具请求修复前后数据和 Java 隐藏测试结果。[此前的 36 题实测](benchmarks/providers-36-v2/README.md)覆盖 10 组配置。[OpenRouter 小样本](benchmarks/openrouter-0.5.1/README.md)另有图片识别验证。

[错题复测与费用](benchmarks/agent-48-v3/recheck/README.md)按原配置重测 20 个失败组合，首轮通过 19 个，另 1 个在补充修复后单独通过。

## 查看任务表现和连接外部 Agent

[0.5.0 的 36 题实测对照](benchmarks/deepseek-0.5.0/README.md)给出了升级前后的通过率、输入用量、缓存命中率和每次成功成本。

- 开启智能筛选后，问答中查找函数调用位置时，插件会尝试先查声明和引用，追踪 Python、Kotlin 的导入别名。Kotlin 检索可识别普通和三引号字符串模板中的真实函数调用。引用校验保留源文件行号，跳过注释和字符串里的示例文本。只给出入口时，插件可以从唯一匹配的文件或函数片段继续查找。结果有截断或范围不明确时，不强求完整清单。
- 引用遗漏或重复、检索请求、提案格式或原文匹配有误时，插件先在本地处理符合约定的无歧义字段，再根据具体错误请求纠正。Java 静态检查发现新错误或 Python 提案漏掉同包示例所需的导入时也可触发纠正。每项任务最多两次有依据的模型纠正，包含根据实际编译或测试失败生成的修改。每个任务仍最多请求模型六次。未知工具和越界操作直接拒绝。[查看失败题复测](benchmarks/agent-64-v4/recheck/README.md)。
- 回答下方点「用量」查看每轮请求、工具耗时、首段延迟、Token 和停止原因。命中率按命中输入占总输入的比例计算。预计节省只计算缓存读取的价差，缺少数据时显示未知。可手动复制 OTLP JSON 追踪记录，不会自动上传。
- 用量面板会标出本轮实际选择的模型、选择方式、费用来源和缓存命中情况。
- 费用优先采用 OpenRouter 返回的请求金额，其次按服务目录或内置参考价估算。百炼显示人民币，其他云服务显示美元。缺少必要信息时显示未知。可用「更多 → 自定义模型单价…」覆盖估算单价，全部清空恢复自动计价。支持分开填写缓存读取、默认写入与 12 小时写入费率，分档写入不再与写入总数重复计费。
- 在本机完成 [SDK 构建](#本机-sdk-构建)后，双击 [benchmark.command](scripts/benchmark.command)。先选「只查模型和价格」核对可用目录，再在「小样本」选择多个模型。云端评测需设置整批预算，可能产生费用。[评测说明](docs/evaluation.md)包含计价口径和报告示例。
- [64 题对照评测](benchmarks/agent-64-v4/README.md)保留 36 道基础题和 12 道 Java 工程题，新增 8 道同包风格题和 8 道复杂检索题。运行 `./scripts/eval.sh --suite context` 可以离线检查新增题。风格题分别记录功能测试与风格规则的结果。可对照[检索与导入修复](benchmarks/agent-64-v4/full-recheck/README.md)和[工具纠错修复](benchmarks/agent-64-v4/tool-recheck/README.md)后的两次全卷。
- [五道错题稳定性复测](benchmarks/agent-64-v4/stability-five/README.md)让四个模型在修复前后各做三遍。两版均通过 59/60 次，20 个模型与题目组合中有 19 个三次全过。报告列出了每次作答的费用和失分原因。
- 要让本机其他 Agent 检索当前项目，在「更多 → 只读 MCP 服务…」手动开启。仅向持有临时令牌的客户端提供允许范围内已保存的文件。详见[连接方式和数据边界](docs/mcp.md)。

## 从需求到代码

任务运行时按 <kbd>Alt</kbd> + <kbd>Enter</kbd> 补充文字，旧输出作废。按 <kbd>Enter</kbd> 排队，只有上一个任务成功、无待审修改且上下文仍有效时才自动发送。失败或中止后用「取回」检查草稿。队列仅留在内存里。编辑模式下可在「更多 → 连接外部 MCP 工具」选择本机工具，调用参数和返回内容要分开确认。详见[外部工具](docs/mcp.md)。

用左上角的分段按钮切换模式。「＋」在当前模式新建会话，历史按钮只列出该模式的记录。旧的混合会话按消息类型拆分。输入草稿、手动附件和待审方案随会话切换，仅在当前窗口内保留。生成中可先停止，再切换模式。

新会话在第一次发送时随回答提炼标题。后续消息和重试不会改名。模型未提供可用标题时，从首条提问和文件名在本地提取主题。
- **问答** 为默认模式。可以直接问“注册接口的参数在哪里校验，哪个调用方负责处理错误？”助手可以按需检索项目，并在回答中引用源码。点击带行号的链接跳转。该模式没有写入入口。
- **编辑** 模式可直接输入“给注册功能增加邮箱格式校验，补齐单元测试”。无需打开目标文件。模型按需查找相关文件、声明和调用点，生成待审提案。模型选中范围可能有遗漏，采纳前请检查调用方和测试。
- **同包风格** 默认开启。行内补全和编辑会参考同包、同语言文件中的命名、缩进、注解和错误处理。比如写 `UserService.save` 时可参考 `OrderService` 的保存方法。编辑模式会在读到目标后找示例，没手动添加文件也生效。示例只供参考，修改示例文件仍需先读取并审阅。
- **当前文件** 自动跟随编辑器。打开允许的项目文本文件，输入区显示「当前文件」。发送或重试时自动带上受预算限制的代码片段。切换标签只更新本地上下文，不会自动发送聊天请求。手动附加同一文件的选区时，首轮优先发送该选区。切换文件后会保留手动附件。
- **补充上下文** 可点附件按钮添加选区、当前文件或多个项目文件，也可用 `@` 搜索文件和代码符号，或者在项目树中右键「添加到 CodeTwill 编辑上下文」。编辑模式下附件可被修改，其他相关文件同样能进入提案。一次最多添加 12 项。
- **粘贴文件和截图** 在输入框按 ⌘V 或 Ctrl+V。复制项目文本文件会像手动添加一样加入上下文。项目外文件会显示路径供确认，仅提供指定文件的图片或 UTF-8 文本片段，不授予工具项目外访问权限。单独复制路径或文件名仍会粘贴文字。文件夹、PDF 和 Office 文档不支持直接解析。
- **发送图片** 粘贴截图、PNG 或 JPEG 后，点击缩略图可预览，点 × 可移除。选择支持图片的模型，例如 [DeepSeek Flash](https://api-docs.deepseek.com/zh-cn/guides/vision/)，输入问题后发送。每次最多 4 张，每个图片文件最多 16 MiB，最长边会缩至 2048 像素以内，转换为 PNG 后合计最多 12 MiB。图片和外部文件只参与当前任务，成功后清除，失败后可移除或重试。多轮检索可能重复发送并计费。重试含已清除附件的旧消息前，请重新粘贴附件。
- **粘贴代码** 在 IDE 编辑器里复制项目代码，直接到侧栏粘贴。取消选区或切换标签后仍可识别原文件。来源、版本和内容一致时显示 `profile.py#12-18`，点击可跳到起始行。输入框字号跟随当前文件名。链接仅显示文件名，发送时和本地历史中保留项目相对路径，便于区分同名文件。发送时优先提供对应选区。改动链接文字会解除引用，当前文件仍按上面的规则参与上下文。
- **粘贴样式** 在「设置 → 工具 → CodeTwill」分别选择是否自动生成行号链接、是否保留文字样式。默认保留粗体、斜体、下划线等，字号仍统一。复制回复中的表格或粘贴 Markdown 表格会显示网格，双击可展开为 Markdown 修改。发送时保留表格的行列。要临时粘贴原文，在输入框右键选「粘贴为纯文本」或「粘贴并保留样式」。
- **键盘与对话** 支持 Enter 或 ⌘/Ctrl + Enter 发送、Shift + Enter 换行。问答文字生成时直接显示标题、段落、引用、分隔线、列表、表格和高亮代码。新内容自动跟随到底部，向上滚动可暂停跟随，回到底部后恢复。生成时可停止。代码块右上角可单独复制。每条回答下方提供复制和重试。
- **选择和复制** 可以在标题、正文、代码和表格之间连续拖选。在消息中按 Ctrl+A 或 ⌘A 会选中当前会话的全部提问和回答。在输入框中只全选草稿。按 Ctrl+C 或 ⌘C 复制，表格用制表符分列，粘贴到电子表格时可保留行列。

## 审阅与撤销

![跨文件修改与原生 Diff](docs/screenshots/review-dark.png)

截图使用隔离 PyCharm 的原生组件、合成工程及模拟模型回复。


1. 侧栏显示待审文件和增删行数。点击文件打开编辑区原生 Diff。可用上一处、下一处或列表定位代码段，逐段、逐文件或一次处理全部待审项目。关闭标签页后可从侧栏继续。
2. 已有文本修改按行差异划分。新建、重命名、移动和删除按整项处理。涉及关联的路径操作需一并处理。删除另行列出路径确认，取消确认会取消整批写入。无法删除含未保存更改的文件。
3. 每次采纳立即生效，拒绝不写入。IDE 撤销可恢复同一批修改。路径变化、目标已存在、只读、隐私规则改变、原文冲突或回复截断时阻止相关写入。未审提案只保存在内存中。重启后需要重新生成。

在「设置 → 工具 → CodeTwill → 侧栏聊天与编辑」或「更多 → 当前模型上下文长度」设置上下文总预算。按服务地址和模型保存，问答和编辑使用同一模型时共享。默认 32,768 Token，可设为 4,096–2,097,152。请按服务实际容量填写，调高本地估算值无法扩大模型窗口。插件为输出预留至多一半，并留约 5% 的估算余量。

普通问答通常从 4,096 Token 起步，编辑、低档推理或目录标有推理能力的默认模型通常从 8,192 起步，其他已识别的推理档位从 16,384 起步。长输入会缩小预留。OpenRouter 还会参考[模型目录](https://openrouter.ai/docs/guides/overview/models)的 `top_provider.max_completion_tokens`。在「用量」里悬停轮次可查看实际请求上限。

服务明确返回输出耗尽且尚未展示正文时，如有余量，插件丢弃残缺内容，将上限最多翻倍并重新生成一次，最高 32,768 Token。已经展示的正文保留为未完成状态。纠错和扩容都可能额外计费，共用每任务 6 轮及评测预算。行内补全使用自己的设置。

同一任务的多轮请求尽量复用开头的指令和问题，把新检索结果追加在后面。相同文件版本已读过的行段会去重。缓存命中由模型服务决定，命中的输入仍占上下文空间。

长对话会优先保留当前问题，尽量保留最近两轮原文和最新检索结果。旧检索结果在本机精简。若最近一次回答特别长，插件优先保留你的指令，缩短回答。需要压缩较早的对话时，结合可用空间、同模型历史缓存命中率和价格判断是否值得生成摘要。模型摘要预期成本过高、超出预算或没有变短时，改用有长度限制的本地摘录。

侧栏显示「上下文已压缩」时，部分细节可能省略。原文保留在本地历史中，摘要只在内存中复用。调大窗口后，原文能放下就直接使用原文。摘要请求会计入用量和轮次，每个任务至多一次，可能产生费用。若单条问题本身过长，插件会提示缩短问题。

每次任务最多 6 轮模型请求，单个提案最多 12 个文件。检索受 IDE 索引和预算限制，引用追踪是候选匹配。问答不执行命令。编辑时可单独授权编译、测试或运行程序，选用临时副本或当前工程。项目设置中的「编辑验证顺序」默认智能选择。

## GitHub 更新源

在「设置 → 插件 → 齿轮 → 管理插件仓库」中点击加号，添加下面的[自定义仓库](https://plugins.jetbrains.com/docs/intellij/custom-plugin-repository.html)。保留默认 Marketplace。

```text
https://github.com/01Steve993/assistant-jetbrains/releases/latest/download/updatePlugins.xml
```

从磁盘安装过的用户，如果 IDE 提示选择更新来源，请为 `dev.luke.assistant` 选择上述地址。在插件页检查更新，自动安装与重启遵循 IDE 设置。此地址跟随 GitHub 最新正式发布，普通代码提交不会触发升级。自 0.3.6 起，GitHub 安装包由维护者签名，公钥证书见 [marketplace.crt](scripts/marketplace.crt)。可用同一 [Release](https://github.com/01Steve993/assistant-jetbrains/releases/latest) 的 `SHA256SUMS` 核对下载内容。

需要回退时先暂停 CodeTwill 自动更新，再从磁盘安装保留的旧版 ZIP 并重启。「设置 → 插件 → 已安装」可停用或卸载。卸载前可在设置和侧栏分别清除凭证与历史。

### 配置其他模型

从 0.3.7 起，原来的「OpenAI 兼容」按地址区分为「OpenAI」和「自定义」。已有配置自动识别，使用第三方服务时选择「自定义」并填写地址。

| 用途 | 服务与地址示例 | 要求 |
| --- | --- | --- |
| 默认两项功能 | DeepSeek · 官方地址固定 | 申请自己的 API Key。聊天用 /chat/completions，补全用 /beta/completions |
| OpenAI GPT | OpenAI · `https://api.openai.com/v1` | 补全下拉框列出目录中可识别的文本模型，悬停查看补全方式。插件按型号通过 Responses 或 Chat Completions 发送光标前后文，要求只返回待插入代码。费用、延迟与原生补全可能不同。 |
| 百炼问答与编辑 | 阿里云百炼（北京） · `https://dashscope.aliyuncs.com/compatible-mode/v1` | 使用北京地域通用 API Key，可切换为对应业务空间地址。请勿使用 Coding Plan 专属密钥 |
| OpenRouter 问答、编辑与补全 | OpenRouter · `https://openrouter.ai/api/v1` | 优先读取[账号目录](https://openrouter.ai/docs/api_reference/models)，目录明确支持文本输入输出和所需参数时，可以用同一个 OpenRouter 密钥经对话接口补全。账号可见不保证每次都有可用上游。 |
| 第三方 OpenAI 格式接口 | 自定义 · `https://example.org/v1` | 基础地址包含需要的版本前缀。聊天返回流式 delta，补全需支持 /completions 的 prompt、suffix 和 text |
| 本地补全 | Ollama · `http://127.0.0.1:11434` | 自行拉取支持补全的模型，名称与服务端一致。使用 /api/generate，聊天使用 /api/chat |

可以保留 DeepSeek 聊天，把补全改成 Ollama。关闭「地址相同时复用聊天密钥」可在同一地址使用不同密钥。换地址后要单独绑定凭证。留空保留该地址已有密钥，勾选「删除已保存的密钥」并应用即可移除。远程地址只接受 HTTPS，本机回环地址允许 HTTP。模型服务失败后不会把代码改发给其他服务。

### 遇到 HTTP 429

插件根据已知错误码区分余额、支出上限、用量和限流，不显示服务端原始错误文本。若 OpenAI 报余额耗尽，请先在密钥所属组织的 [Credit grants](https://platform.openai.com/settings/organization/billing/credit-grants) 查看有效额度。符合条件的 ChatGPT 订阅可[领取 API 额度](https://developers.openai.com/api/docs/guides/chatgpt-api-credits)，需绑定接收组织。若触及支出上限，请核对提示中对应的密钥、项目或组织设置。短时限流可按提示等待后重试。参见 [OpenAI 错误码](https://developers.openai.com/api/docs/guides/error-codes) 和 [DeepSeek 错误码](https://api-docs.deepseek.com/zh-cn/quick_start/error_codes)。

## 补全方式和限制

修改一个可以解析的签名后，点击编辑器上方的「下一处」，或在查找操作中搜索「CodeTwill · 下一处编辑」。确认目标并打开「预览改动」，采纳前不会写文件。现有行内补全快捷键保持不变。可在「设置 → 工具 → CodeTwill」关闭智能预测。每天每份 IDE 配置最多 20 次额外预测请求，在「更多 → 补全状态」查看次数和费用。

自动补全可在 60 秒内复用当前工程最近一条建议。文件、文档版本、光标、前后文和请求配置都需要匹配。手动触发可重新生成。

- 灰色建议出现后，按 `Tab` 全部采纳。按 `⌘→`（macOS）或 `End`（Windows、Linux）逐行采纳。每按一次接收一行，剩余部分继续显示。中途按 `Tab` 采纳余下内容，按 `Esc` 放弃余下内容。采纳同一条建议不会再次请求模型。
- 快捷键跟随 IDE 键位方案。可在「设置 → 工具 → CodeTwill → 行内补全」查看当前绑定，在「设置 → 键位映射」中搜索 `Insert Inline Completion` 修改。
- 在「设置 → 工具 → CodeTwill → 行内补全」填写「Token 上限」（1–4096，默认 512）。「按上下文自动调低」默认开启，成员访问如 `repo.` 用 64，普通表达式如 `return` 用 128，新方法体通常用 256，类体或注释引导的实现用 512。每次取场景值和手动上限中较小的值。取消勾选后，每次使用填写的固定上限。
- 上限只约束单次行内输出。输入仍优先使用当前文件，最多约 4096 个估算 token。按语言使用注释包装声明，光标后的代码通过 suffix 单独发送。「更多 → 补全状态」会显示实际请求上限，模型可以提前结束。
- 支持调节推理强度的 OpenAI 补全模型会显示独立「思考强度」下拉框。默认选该模型最低可用档位，如关、极低或低。设置随服务和模型保存，独立于问答和编辑。原生前后缀补全和没有已知档位的模型隐藏此项。较高档位可能增加延迟和消耗。
- 在 `repo.`、`repo.lo` 等成员访问位置，利用导入、类型标注、文件名和 IDE 项目索引定位声明，尝试 PSI 引用解析，最多选两个调用示例。
- 新方法和空行也会查找同包风格。Python 优先查同目录，Java 和 Kotlin 核对包声明，必要时用索引查同模块其他目录。每次补全最多加一段，编辑每轮最多两段。每段最多 12 行、约 240 个估算 token。超时、被排除或没有合适片段时可不带示例。可在「CodeTwill · 项目隐私」关闭「智能筛选」，补全会限于当前文件，编辑仍可按需调用检索工具。
- 这版使用公共 PSI 和语言规则，未引入专用 K2 分析、完整 Python 类型推导或向量检索。同名类、推断类型、复杂链式调用和动态语言可能漏检或误排。尚未建立优于 Continue 或通义灵码的效果结论。
- IDE 候选列表打开时也能显示行内建议。可稳定清洗的完整首行会先显示，存在围栏或后缀歧义时等整段返回。达到输出上限时只保留已换行的代码，断流或内容被过滤时撤回未采纳的预览。可在侧栏「更多 → 补全状态」查看最近一次补全的模型、耗时或失败原因。
- 如果没有建议，先检查项目开关、排除规则、索引状态和模型是否支持前后缀补全。建议避免同时启用多个自动补全提供器。插件启用后在支持的源文件中优先参与原生补全。

## 隐私与存储

- 应用模型配置并启用补全后，符合条件的项目片段可能自动发往所选服务。聊天发送输入、允许的引用、必要历史，编辑时还会发送目标片段。具体范围和私密文件处理见 [隐私说明](docs/privacy.md)。
- API Key 交由 IDE PasswordSafe 管理，配置文件仅保存服务、模型和选项。插件不向开发者上传项目或用量。执行外部命令需要单独授权。临时副本不能限制进程访问网络和其他文件。
- 会话历史以本地明文 JSON 保存在 IDE system 目录的 `assistant/` 下。即使原始引用未独立保存，回答和提问也可能含代码。可在侧栏删除会话。

## 构建与验证

### 本机 SDK 构建

本地已安装 262 平台 Android Studio、JDK 25、Kotlin 编译器 2.4、bash 和 zip 时，可以直接运行以下命令。默认读取 macOS 的 `~/Applications`。使用其他目录时设置 `AS_HOME`、`IDEA_HOME`、`PYCHARM_HOME` 到各自含 lib 的 Contents，必要时指定 `KOTLINC` 和 `JAVA_HOME`。

```bash
./scripts/build.sh
./scripts/test.sh
./scripts/smoke.sh
```

第二条命令重新打包并执行离线测试。第三条需要 python3，默认只用隔离配置启动 PyCharm，用本机回环服务测试同一 ZIP。可用 `CODETWILL_TEST_ZIP` 显式固定用于冒烟和评测的 SDK 单 JAR 安装包。运行 `UI_SMOKE=1 ./scripts/smoke.sh` 可在隔离图形环境验证原生差异、主题、键盘和结构操作撤销。测试插件仅存在于沙箱，用户安装包中不含测试入口。

### 发布更新

本机调试可运行 `python3 scripts/install-pycharm.py --upgrade`，仅面向当前用户的 PyCharm。发布时同步修改 `build.gradle.kts` 和 `plugin.xml` 的版本，完成上述 SDK 测试后，用 JDK 25 和 Python 3.9+ 执行 `python3 scripts/prepare-release.py`。签名密钥由维护者另行保管，可通过 `CODETWILL_KEY` 指向仓库外的私钥文件。请保留通过 IDE 验证的原始 ZIP，并将 ZIP 和 JAR 的 SHA-256 写入对应版本的 [ide-results.json](benchmarks/release-1.0/ide-results.json)。签名前脚本检查两个指纹、描述、图标和许可。签名工具通过校验后只读取已核对的包，签名后再次逐项比对内容。

在 GitHub 上为已推送的提交创建 `v<版本>` Release 草稿，附上 `build/marketplace/<版本>/` 下的 `codetwill-<版本>.zip`、`updatePlugins.xml` 和 `SHA256SUMS`。确认三个文件齐全后发布为 Latest。清单指向该版本固定的 ZIP，已发布的版本请勿覆盖。

JetBrains Marketplace 首次提交由维护者在网页完成。首版获批后，发布后续正式版时，[自动送审工作流](.github/workflows/marketplace.yml)会下载上述三个附件，核对哈希、签名、插件描述及版本号，再把签名 ZIP 提交至 Marketplace 审核。可在 [Actions](https://github.com/01Steve993/assistant-jetbrains/actions/workflows/marketplace.yml) 查看结果。普通推送、草稿和预发布版不会送审。

在仓库的 Settings → Secrets and variables → Actions 中，将 [Marketplace 发布令牌](https://plugins.jetbrains.com/author/me/tokens) 保存为 Secret `MARKETPLACE_TOKEN`，将变量 `MARKETPLACE_UPDATES` 设为 `true`。需要暂停送审时将该变量设为 `false`。签名私钥只在本机使用。

### Gradle 路径

仓库保留 Gradle 9.3.1 Wrapper 和 IntelliJ Platform Gradle Plugin 构建配置。需使用 JDK 25，并能下载 Gradle 和依赖。当前实测安装包由上面的 SDK 脚本生成。GitHub Actions 还会独立执行 Gradle 构建和结构检查。

```bash
./gradlew offlineChecks buildPlugin verifyPluginStructure
```

本地通过 `IDE_HOME` 指向 262 基线 SDK。设置三款 IDE 对应的环境变量后可以运行 `./gradlew verifyPlugin`。不同模型的生成质量请按项目需求评估。

## 工程目录

| 目录 | 内容 |
| --- | --- |
| core | 提示预算、文件策略、文本清理、编辑快照 |
| languages | Java、Kotlin、Python 声明和调用筛选 |
| src/main/kotlin/dev/luke/assistant | IDE 行内建议、项目索引、模型通信、设置、聊天和编辑 |
| fixtures | 两个模块的 Kotlin、Java 与 Python 样例，包含光标占位符 |
| tests/offline、tests/smoke、tests/eval | 离线断言、IDE 沙箱测试和 Agent 任务评测 |
| scripts | 本机构建、离线验证和集成测试脚本 |

项目采用 [MIT 许可](LICENSE)。构建依赖和参考来源见 [NOTICE](NOTICE.md)。
