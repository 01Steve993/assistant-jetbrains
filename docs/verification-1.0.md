# CodeTwill 1.0 编辑与验证

[English](#english) · [隐私政策](privacy.md) · [验收记录](../benchmarks/release-1.0/README.md)

## 第一次使用

进入「编辑」，输入“给注册接口增加邮箱校验，补上无效地址和正常地址的单元测试”。手动附件可选。复杂任务会显示计划，可以调整步骤和本次验证顺序，或先停下。确认计划只决定处理方向。每次运行前还要检查实际命令及授权。只想看调用链时，使用「问答」。

| 场景 | 选择 | 怎样审阅 |
|---|---|---|
| 局部文案或小改动 | 智能选择通常先审阅 | 点文件打开原生 Diff，逐段、逐文件或整批处理。采纳后可选「验证当前工程」 |
| 测试、构建、敏感逻辑、增删移动或跨文件修改 | 智能选择优先使用副本 | 先检查计划、候选内容和拟用命令。查看运行结果，再决定采纳范围 |
| 需要实际工程的本地依赖或环境 | 采纳后按需验证 | 副本失败不会直接切到原工程。核对采纳结果和保存清单后，单独批准当前工程运行 |
| 只需要跑某条命令 | 在「编辑」明确请求 | 核对模型给出的用途、程序、参数和目录。中止或拒绝不会启动该命令 |

项目设置中的「编辑验证顺序」可固定一种顺序。选择「智能选择」时，插件在本地判断，拿到提案后会再核对实际文件和改动。单纯选择文件或切换模式不会运行命令。可从「更多 → 项目规则…」预览并选择适用于相应目录的 `AGENTS.md`。规则只能提供约束，不能授权进程或放宽排除范围。

## 授权前看什么

1. 核对修改范围。临时副本会复制当前项目允许的本地文件，包含未提交、未跟踪及未保存的可用内容，并叠加候选修改。检查排除规则、文件上限和依赖。项目过大、工具链缺失或配置不能映射时，请看具体原因。
2. 核对工作目录和完整参数。插件只在任务与受影响模块一致时复用已选的简单 Gradle 测试配置，也会按工程结构建议 Gradle、Maven、unittest 或 pytest。运行的是独立命令，原 IDE 配置的前置步骤、环境变量和自定义运行器不会自动复制。需要指定命令时逐行填写参数，避免拼接、重定向和密钥。只批准理解且可信的程序。
3. 核对副作用。**临时副本只隔离插件写入的工程内容。** 构建、测试、解释器、项目脚本仍有本机用户权限，可能写入其他目录、访问网络或产生费用。进程使用有限的环境变量和独立临时目录，未必具备平常的依赖缓存。隐私排除规则无法限制你授权的进程。
4. 决定是否运行。默认逐次确认。仅符合条件的标准 Python 测试允许在本项目打开期间记住同一副本快照、程序、工作目录和参数的授权。「更多 → 撤销测试授权」可清除。涉及实际工程、项目脚本或非标准参数的命令均需单独确认。运行期间可以停止，也可从菜单撤销授权。插件尝试结束启动程序及其子进程。主动脱离进程组的后台程序可能需要单独处理，外部副作用可能保留。

## 怎样看结果

- 「测试通过」需要对应测试程序的有效执行证据。Gradle 和 Maven 只统计本次测试范围内有更新、计数与用例符合的标准 XML 报告。Python 检查对应测试程序的结束摘要。跳过的测试不计入通过数量。退出码 0、仅编译、零测试和没有可识别测试证据的普通程序分别显示。结论仅覆盖这次命令实际运行的范围。
- 失败后展开验证记录，核对测试数量、退出状态、精简诊断和未验证项。受控修正只接收必要错误类别与核对过的位置。单任务最多 6 次模型请求，其中最多 2 次有证据的纠正。新候选要重新检查。超时、取消、缺少环境或没有新证据时不会无限重试。
- 改动文件、修改采纳组合或切换验证范围后，旧结论不能代替新验证。已采纳的内容不会自动覆盖。需要进一步修改时审阅新的 Diff。删除仍要单独确认。IDE 撤销只处理插件采纳的修改。
- 重新打开会话可查看历史结论，不能恢复旧命令或授权。中断后可通过「更多 → 检查验证副本…」查看残留位置，先确认没有活动检查，再处理本机残留文件。

## 安装与回退

使用 SDK 构建或已核对指纹的本地 ZIP。在隔离实例中打开「设置 → 插件 → 齿轮 → 从磁盘安装插件」，选择目标 ZIP 并按 IDE 提示重启。候选包与回退包共用插件 ID `dev.luke.assistant`，同一实例保留一份。日常环境升级前请先结束任务，备份 IDE 配置、项目工作区设置和 IDE system 下 `assistant/` 的本地历史。不要把凭据导出到项目中。

回退到 0.6.0 时以同样方式选择原包。若 IDE 不允许直接降级，先卸载插件，保留配置，再安装原包。旧版会忽略验证顺序和新记录字段，重写历史后可能丢失这些新增字段。需要恢复完整新版记录时请使用备份。压缩摘要与临时授权只驻留内存。升级、降级及恢复历史均不会自动重启进程。

## English

Choose **编辑** to work on a change. The local planner prefers a temporary copy for sensitive work, tests, path changes and edits across files. Smaller changes can go straight to the native diff. Override the order in project settings or the task plan. **问答** and the MCP server remain read-only. Project rules require opt-in by directory.

Review the proposed files, executable, arguments, working directory and scope before running a check. A compatible Gradle configuration contributes a task name only. IDE hooks, custom environments and dependencies may be unavailable. You can specify a program with one argument per line. No implicit switch to your working tree. A working-tree check requires explicit approval and may first ask to save listed documents.

**The temporary copy does not confine the process.** It includes eligible local files, unsaved text and proposed edits. Project scripts can access external files and networks, incur costs or change state outside IDE undo. Run only trusted code. Only eligible standard Python tests can reuse an identical copy approval during the open project session. Revoke in **更多 → 撤销测试授权**. Stopping targets the launcher and its workers. Detached processes and external side effects may survive. Use **更多 → 检查验证副本…** to locate possible leftovers after interruptions.

Review the scope and evidence. A successful exit alone does not establish that any tests ran. A failed check may inform a revised diff. A changed selection or file invalidates the earlier result. Review each revision before applying it. Restoring a conversation never replays commands. For rollback, back up local history and IDE settings, stop ongoing work and install the previous 0.6.0 ZIP from disk. The older version ignores the new fields and can drop them when saving.
