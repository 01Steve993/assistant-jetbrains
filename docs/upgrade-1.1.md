# CodeTwill 1.1.0 使用与回退

[English](#english) · [隐私政策](privacy.md) · [验收记录](../benchmarks/release-1.1/README.md)

本地候选包继续使用 `dev.luke.assistant`。通过「设置 → 插件 → 齿轮 → 从磁盘安装插件」选择已经核对的 ZIP，按 IDE 提示重启。每款 IDE 有自己的配置和 PasswordSafe。升级同一配置时可继续使用原凭据。不要把密钥放入工程文件或聊天。

## 改完签名后

1. 在 Java、Kotlin 或 Python 中给可解析的函数末尾加一个必填参数，或修改函数名。IDE 索引就绪时，插件尽量在修改前保存声明和引用关系。输入停顿后会检查内容、调用关系、权限和项目版本。
2. 编辑器上方出现「下一处」或「待核对」时，点击文件名跳转。也可以查找操作「CodeTwill · 下一处编辑」。多个位置可从总数菜单选择。不会自动移动光标。忽略后同一变更在近期记录内不会反复出现。
3. 有唯一改法时点「预览改动」查看 Diff。用同名同类型形参可以直接生成本地建议。若只有相符的候选变量名，最多请求一次行内模型，从候选里选择一个，结果仍需确认。调用处没有明确的业务值，或仅能识别为方法引用时，保留位置供核对。
4. 需要更多上下文时，在相关文件上问“哪些调用和测试受影响”。问答可以带上修改前已确认的路径和行号。要同步更新，切换到编辑并说明具体取值规则。插件要求模型重新核实引用，最终以 Diff 和实际测试为准。动态分派、复杂泛型、命名参数、非标准目录和未完成的索引都可能降低覆盖率。

「设置 → 工具 → CodeTwill」可独立关闭下一处预测。关闭行内补全、项目智能筛选或撤销发送代码许可，也会停止预测。自动请求仅使用行内配置，不会借用对话模型。普通补全优先。开始新的输入、切换项目或撤销许可会丢弃过期建议。常规 Tab、逐行采纳及 IDE 原有候选仍可用。

预测额外调用以 IDE 配置为单位，每个本地自然日最多 20 次。多个项目共享，重启保留。已发请求即使取消也可能收费。三款 IDE 分别计数，聊天和普通补全不计入这个次数上限。「更多 → 补全状态」列出已发次数、分币种已知费用和费用未知次数。次数上限不能限制服务商总账单。

## 持续任务和验证

| 目的 | 操作与边界 |
| --- | --- |
| 修改正在处理的需求 | 输入文字，点「补充本轮」或按 Alt + Enter。待处理的旧回答作废，已发送请求仍可能产生费用。已执行的外部操作不会倒退。 |
| 发下一条独立消息 | 点「排队」或按 Enter。当前任务成功、无待审修改且上下文仍有效时才继续。引用、当前文件、模型、权限或凭据变化可以暂停队列。点「取回」恢复草稿。 |
| 恢复工作 | 重启后从历史核对中断状态和已执行的操作。未发送队列和未采纳的提案只在内存里保留，不恢复权限，不自动重试。 |
| 验证候选 | 在计划中核对先验证或先审阅的顺序，运行前检查可执行程序、参数、范围和工作目录。修改候选或验证输入后重新检查。 |
| 查看成本 | 回答下方点「用量」，查看首选依据、纠错原因、使用的模型与档位、缓存及费用。换模后各轮的总额可以核算，只有配对对照才能计算因换模增加或节省的金额。 |

项目超过 8,000 个文件或 64 MiB 时，可从根目录指定明确的 Gradle 任务，例如 `:app:test`。在可以静态核对的常规工程中保留原设置、脚本和必要构建配置，按任务与依赖纳入源码、测试和未保存修改，仅省去无关模块的常规源码树。检查授权窗口列出的范围。动态配置、复合构建、缺失或排除必要输入、链接、必要模块本身超限时可能无法验证。不会悄悄缩小范围或改跑真实工程。命令仍拥有本机用户的系统权限。

测试是否通过取决于本次指定任务的有效证据。只编译、零测试、跳过测试或旧报告都不足以证明通过。见[执行与授权](verification-1.0.md)、[外部 MCP 工具](mcp.md)和[同服务选模](routing.md)。

## 回退

1. 先停止任务，核对外部命令和工具是否已经产生改动，保存仍需要的草稿。退出 IDE 前备份本机设置和会话。不要导出明文密钥。
2. 用同一 IDE 的「从磁盘安装插件」选择先前可信 ZIP，核对版本及 SHA-256，重启后检查问答、编辑和补全设置。若 IDE 拒绝降级，关闭 IDE 后仅替换该插件的安装目录，保留 IDE 配置、PasswordSafe 和项目目录。
3. 同版本号的不同构建应按指纹区分。回退后旧版本可能不显示新增的预测或缓存写价设置。再次升级后复核。回退插件无法撤销源码修改、外部工具副作用和模型费用。

## English

This local candidate keeps the original plugin ID. Install the verified ZIP from disk in the intended IDE profile and restart if prompted. Credentials stay in the IDE's PasswordSafe. Back up local settings and history before a downgrade.

A signature change or rename can suggest related call sites in Java, Kotlin and Python. The plugin looks up declarations before edits, ranks references locally and leaves navigation and acceptance to you. Some calls only show a location. A compatible completion model can choose from local variable names for one eligible site. Turn off smart next edits in Tools → CodeTwill. Extra automatic predictions are limited to 20 dispatched requests per IDE profile per local day, across projects. Cancelled requests may still incur charges. Chat and ordinary completions have separate usage.

Alt + Enter updates an active request. Enter queues a follow-up. Use the retrieve action if the context changed. A restart restores saved history and interruption details, without restarting commands or queued work. External MCP tools require project-specific access, per-call approval and separate confirmation before forwarding results.

When a full temporary copy would exceed 8,000 files or 64 MiB, specify a Gradle task such as `:app:test` at the root. Only statically supported builds can use a reduced source set. Check the listed scope before authorizing a local command. Test evidence covers only the actual tasks. A copy cannot restrict local process privileges. To roll back, stop active work and reinstall the previous verified package in the same profile. Review the project and any external effects separately.
