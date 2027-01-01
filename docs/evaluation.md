# CodeTwill 评测与计价

日常问答和编辑在回答下方点「用量」，可查看每轮用量、费用来源、耗时和检索记录。**批量评测在单独的 PyCharm 沙箱中运行**，只使用仓库内的合成样例。评测入口随源码提供，日常使用插件不需要安装评测工具。

**1.0.0 整版对照**使用单独的[运行规程](../benchmarks/release-1.0/campaign.md)，将旧版和新版的固定模型、自动选择配对比较。[本轮实测](../benchmarks/release-1.0/results.md)完成 1,120 次作答和 1,863 次请求，服务回执共 1.116230865946 美元。64 道回归题与[72 项独立任务](../benchmarks/release-1.0/cases.md)分开报告。日常菜单里的试跑不会计入验收。

0.6.0 新增[同服务路由评测](routing.md)。原 64 题保留为回归卷。新增开发卷和独立验收卷各 72 题，24 道试跑题包含在开发卷内。

## 第一次运行

在 macOS 上按 [SDK 构建说明](../README.md#本机-sdk-构建)运行 `./scripts/build.sh`，准备 PyCharm 和 Python 3。双击 [benchmark.command](../scripts/benchmark.command)，也可从仓库根目录运行 `./scripts/benchmark.command`。

| 菜单 | 用途 | 模型推理请求数 |
| --- | --- | --- |
| 1 只查模型和价格 | 查看模型 ID 和当前时段、1024 输入 Token 对应的每百万 Token 输入与输出单价 | 0 |
| 2 小样本 | 定位、重命名、边界修复、创建测试各一题，建议首次使用 | 每个模型最多 12 次 |
| 3 基础卷 | 36 题，每题最多 6 轮，按题轮流运行所选模型 | 每个模型最多 216 次 |
| 4 基础卷离线回放 | 用脚本驱动检索和编辑流程，无需密钥 | 0 次外部推理 |
| 5 验证 OpenRouter 模型 | 回车按目录顺序选取符合价格条件的型号，或手动指定 ID。只发合成短消息，可能计费 | 最多 6 次 |
| 6 同包风格与复杂检索 | 8 道编辑题和 8 道引用定位题 | 每个模型最多 96 次 |
| 7 Java 工程卷 | 12 道隔离编译和行为测试题 | 每个模型最多 72 次 |

1. 先选 `1` 查询模型和价格，再选择平台。百炼使用北京地域通用 API Key，请勿使用 [Coding Plan 专属密钥](https://help.aliyun.com/zh/model-studio/coding-plan-faq)。OpenRouter 查询使用普通推理密钥，优先读取[账号目录](https://openrouter.ai/docs/api_reference/models) `GET /api/v1/models/user`，仅当接口返回 404、405 或 501 时改查同一服务的 `/models`。空目录、鉴权失败、限流或网络故障不会改用更宽的列表。
2. 准备进行可能收费的评测时，重新打开入口，选择 `2`、`3`、`6` 或 `7`。在终端隐藏输入对应平台的 Key，输入多个模型序号，例如 `2,5`。确认任务总量和最大请求数后输入整批预算。预算留空会取消云端评测。
3. 结果保存在 `build/eval/`，打开最新的 `.md` 阅读比较表，同名 `.json` 保留每轮测量数据。报告不保存密钥、提示词、模型原文或工具参数。

OpenRouter 批量实测在推理前检查所有 `--model` 参数。任一模型不在当前聊天目录中，整批都会停止。手填价格不能跳过检查。新型号、别名和闭源模型按目录展示，短测记录不影响候选。平台仍可能对具体调用返回 403。OpenAI 和 DeepSeek 直连各自读取 `/models`，OpenAI 官方服务中的 GPT-5.2 Pro、GPT-5.4 Pro、GPT-5.5 Pro 和 GPT-5.3 Codex（含日期快照）自动使用 Responses，其他对话型号继续用 Chat Completions。Pro 的最低可选思考档是 `medium`，Codex 是 `low`。批量比较时选择所有参测模型共同支持的档位，或使用各自默认值。

单独运行 `./scripts/eval.sh --live openrouter --verify-models` 时，留空自动选择，或用 `--model MODEL_A,MODEL_B` 指定。候选仅限有可用价格的文本模型，每百万 Token 输入不高于 2 美元，输出不高于 8 美元。每次至多 6 个模型，请求将输出限制设为 48 Token。部分服务返回的计费输出量会超出该值，请留意账单。普通 `--list-models` 不做这些短测试。

每批限一个服务。百炼按人民币计价，其他云服务按美元计价。跨服务比较请分别运行，再合并报告。脚本不读取 PyCharm 凭证库和自定义单价。自动化环境可向本次进程注入 `CODETWILL_EVAL_KEY`，不要将密钥写进参数、源码或报告。Finder 入口总是使用交互输入。

## 命令行

以下命令只查询目录或离线回放。北京业务空间专属地址可附加 `--workspace` 和空间 ID。其余服务还支持 `deepseek`、`openai` 和本机 `ollama`。

```bash
./scripts/eval.sh --live bailian --list-models
./scripts/eval.sh --live openrouter --list-models
./scripts/eval.sh
./scripts/eval.sh --help
```

下面的命令会调用真实模型，**可能产生费用**。第一条只测一道题，模型通过序号选择。第二条需将占位 ID 换成当前目录中两个有参考价的模型，按 4 道题、2 次重复、每次最多 3 轮执行，共最多 48 次推理请求。

```bash
./scripts/eval.sh --live bailian --case locate --max-rounds 3 --budget 1
./scripts/eval.sh --live openrouter --model MODEL_A --model MODEL_B \
  --case locate --case rename --case boundary --case test \
  --repeat 2 --max-rounds 3 --budget 1 --output build/eval/router.json
```

- `--model` 可重复或用逗号分隔。可省略以交互选择。`--case` 可重复，省略时运行当前题库的全部题目。默认 `--suite standard` 为 36 题，另有 `--suite engineering` 的 12 道工程题。`--repeat` 范围为 1 至 100。`--max-rounds` 范围为 1 至 6。`--effort` 需所选模型都支持。
- 云端实测必须指定预算，交互方式可在运行时输入。单模型可同时指定 `--input-rate`、`--output-rate` 和可选的 `--cached-rate`，均按百万 Token 计。多模型实测自动定价。Ollama 不强制预算，无定价时费用未知。
- `--output` 必须是 `build/eval/` 目录下未使用的 `.json` 文件名。未指定时按时间取名。同名 Markdown 已存在也会拒绝覆盖。

## 费用如何计算

| 来源 | 适用范围 |
| --- | --- |
| 服务商报告 | 优先取 [OpenRouter 使用量](https://openrouter.ai/docs/cookbook/administration/usage-accounting)的 `usage.cost`，包括明确返回的零费用 |
| 自定义单价 | 仅覆盖估算。IDE 在「更多 → 自定义模型单价…」配置，清空恢复自动计价。命令行单独指定 |
| 目录估算 | 解析[百炼模型目录](https://help.aliyun.com/zh/model-studio/list-models)的价格区间与时段，或 [OpenRouter 账号模型目录](https://openrouter.ai/docs/api_reference/models)的每 Token 单价、上下文阶梯及 UTC 时间段。IDE 目录缓存 15 分钟 |
| 参考估算 | 仅适用于已识别的官方 [DeepSeek](https://api-docs.deepseek.com/quick_start/pricing/) 和部分 [OpenAI](https://developers.openai.com/api/docs/pricing?latest-pricing=standard&latest-pricing-expanded=true) 文本模型。上述四种 Responses 型号参考价于 2026-12-31 核对，其余参考价于 2026-12-28 核对，模型和有效范围见 [Tariffs.kt](../src/main/kotlin/dev/luke/assistant/providers/Tariffs.kt) |

按单轮的未命中输入、缓存命中输入和输出分别乘单价再求和。无独立缓存价时统一按普通输入计。若缓存价不同且缺少命中用量，或缺少其他必要信息，该轮估算为未知。某轮无费用时整题费用未知，报告仅在覆盖完整时显示总费用与均价。明确为零的价格和未知价格分开处理。

[百炼阶梯计价](https://help.aliyun.com/zh/model-studio/model-pricing)按十进制换算，1K 为 1,000 个 Token，1M 为 1,000,000 个 Token。若第一档上限为 32K，输入 32,001 个 Token 时，整笔请求按第二档单价估算。

百炼按响应结束时刻估算，其他服务按请求开始时刻估算。北京时间分时规则仅覆盖已配置时段与 [2026 年](https://www.beijing.gov.cn/zhengce/zhengcefagui/202511/t20251104_4258873.html)、[2027 年](https://www.forestry.gov.cn/lyj/1/szxx/20261105/695102.html)假期。跨时段、路由差异、免费额度、折扣、非文本附加费和价格变动都可能影响最终账单。

**预算是本机的预检查，无法保证账户扣费上限。** 所有模型、题目和重复次数共用一份预算。每轮发送前按消息字节数加格式余量、无缓存命中和完整输出上限预估，可能提前停止。完成后按返回费用或估算更新已知花费。无可用预估价、剩余额度不足或无法核算本次费用时停止后续推理并保留已测记录。需要严格限制支出时，请同时在服务商侧限制额度。

## 题目与判分

每次运行创建独立的 IDE 配置和索引。每题从空会话、零附件、无当前文件开始，经过实际的工程检索、工具调用与提案校验。题目和参考答案放在工程外。默认 36 题使用包含 17 个 Python、Kotlin、Java 源文件的两模块项目，仅检查引用和内存提案，不执行生成的代码。

| 分组 | 数量 | 判分条件 |
| --- | ---: | --- |
| locate | 8 | 引用定义和所有调用的相对路径与行号，排除导入行 |
| rename | 6 | 同步替换声明与关联调用，检查文件范围与最终文本 |
| fix | 14 | 修复指定边界、单位换算和条件逻辑，保留其余文本 |
| test | 4 | 在指定路径创建符合要求的测试，按非空行比较 |
| path | 2 | 移动或重命名文件，保持内容并更新导入 |
| combined | 2 | 完成两项相关改动，包括重命名与修正重试边界 |

[题库](../tests/eval/suite.py)、[样例源码](../tests/eval/fixtures/)和[判分器](../tests/eval/Evaluation.kt)共同决定题集版本。严格比较会拒绝某些语义等价的实现。工具执行成功表示调用没有抛错，检索是否命中以及最终结果是否正确由任务判分反映。

### 12 道可执行工程题

命令行显式选择 `--suite engineering` 后，评测使用 [8 个模块、19 个 Java 文件](../tests/eval/engineering/)组成的合成项目。[工程题](../tests/eval/engineering.py)含 6 道业务逻辑修复、4 道跨模块接口迁移、2 道从 180 行配送合同定位规则并实现的长上下文题。参考修改只用于离线回放和自检，真实提案通过文件范围检查后按行为判分。

以下命令在仓库根目录运行。第一行离线自检，第二行调用真实服务，产生费用。比较推理档位时保持模型、题库和轮次上限相同，分别使用 `low`、`medium`、`high`、`xhigh`。

```bash
./scripts/eval.sh --suite engineering
./scripts/eval.sh --suite engineering --live openai --model gpt-5.3-codex --effort low --budget 1
```

[执行器](../tests/eval/java_checks.py)需要 macOS 的 `sandbox-exec` 和 JDK。预检会先编译并运行已知正确的样例，失败即停止。只有题目允许的现有源文件可提交修改。每题把候选代码和隐藏断言复制到独立临时目录，使用 `javac -proc:none` 编译，再运行测试。两个进程都不继承密钥，禁止联网和启动子进程，编译器仅能向临时目录写文件，测试进程不能写项目。每阶段最多 8 秒，Java 堆上限 128 MiB。

报告区分 `compile_error`、`test_failure` 和 `timeout`。不满足提案要求的题不会进入编译环节。检查 `metrics.outcome` 可辨别 `invalid_proposal` 等具体原因。任务延迟统计只计 Agent 生成提案的过程。三套题分别生成报告，使用下方脚本对比时按题库分开运行。

### 16 道同包风格与复杂检索题

[新增题库](../tests/eval/context_suite.py)放在单独的两模块工程里，含 36 个合成文件。每次从空会话开始，模型自行决定检索哪些文件。基础卷、Java 工程卷和本卷合计 64 题。下面的第一条命令使用离线回放，第二条会调用真实服务并计费。

```bash
./scripts/eval.sh --suite context --replay scripted --replay faulty
./scripts/eval.sh --suite context --live openai --model gpt-5.3-codex --effort medium --budget 0.60
```

**复杂检索**共 8 题、35 个预期位置。覆盖同一文件多次调用、注释和文档字符串、递归、超长行、Python 与 Kotlin 导入别名、Java 重载和跨模块同名文件。声明与调用同处一行时只报一次，漏报、多报、重复或行号不符都判失败。离线脚本已知符号和别名，实际模型只收到自然语言问题。

**同包风格**共 8 道编辑题，分别用 3 个 Java、3 个 Python 和 2 个 Kotlin 场景检验代码习惯。目标旁边有一个用途相近但实现不同的文件，题面不提供文件名和评分规则。每题必须限定修改范围、通过隐藏行为测试并符合该题的风格规则，例如沿用同包的时间转换 API、生成器写法或集合流水线。`checks.behavior` 记录行为测试结果，`checks.missed` 列出未满足的风格规则。`style_mismatch` 表示功能正确但至少一项风格规则未通过。未提交有效提案的题仍计入总题数。这里测的是 Agent 编辑，不能直接推断行内补全的采纳率。

[风格判分与隔离执行](../tests/eval/context_checks.py)使用 macOS `sandbox-exec`、本地 JDK、Kotlin 编译器和 Python 3。在发送实测请求前，每种参与的语言先运行一份参考解。测试进程只读临时工程及所需运行库，不继承评测密钥。回放中的 `faulty` 故意返回错误引用或缺失实现，命令退出码 1 属预期。运行 `source scripts/sdk.sh` 后可以用 `python3 -B -m unittest discover -s tests/eval -v` 验证题库和判分。

## 对比和回归

[64 题优化前后对比](../benchmarks/agent-64-v4/README.md)记录两份 0.5.3 构建在四个模型上的配对结果、各题费用和单独的检索工具对照。

[四模型全量复测](../benchmarks/agent-64-v4/full-recheck/README.md)对照上次完整结果，分别统计修复后的 256 次真实作答、DeepSeek 诊断样本和两份固定提案的离线回放。

[三道错题交叉复测](../benchmarks/agent-64-v4/three-task-recheck/README.md)记录同包示例筛选、边界输入验证和四模型成本。流式请求的轮次记录可区分服务返回错误事件（`STREAM_ERROR`）、无正文且缺少结束标记（`STREAM_INCOMPLETE`）和正常结束但正文为空（`EMPTY_RESPONSE`）。这些标记只用于诊断，保留已返回的费用，不增加重试次数。

[工具纠错后的 64 题复测](../benchmarks/agent-64-v4/tool-recheck/README.md)区分 GLM 时间转换题的真实结果与故障顺序回放。全卷对比使用上次完整的 256 个组合，紧邻修复前的三题专项另列。

[五道错题的稳定性复测](../benchmarks/agent-64-v4/stability-five/README.md)在同一题库上用两版插件分别重跑。每个模型每题独立作答三次，分别统计通过次数、三次全过的组合数和费用。补充行为检查与正式计分分开。

[失败题复测](../benchmarks/agent-64-v4/recheck/README.md)取上轮新版至少有一个模型未通过的全部题目，四个模型各跑一遍，分别核对原失败组和原通过组。额外的间接定位验证单独计费和列示。

启用智能筛选后，问答模式会为明确的调用位置问题预查声明与引用。预查计入第一轮工具次数，工具时间可能早于该轮模型请求。若入口唯一且可见片段中只有一个被调用的导入名，插件会继续查找该符号。`[entry]`、`[import]` 和 `[non-call]` 分别标记入口、导入和非调用引用。只有检索未截断、声明来源明确且用户要求完整清单时，才核对重复、遗漏和多报。检索基于源码文本，无法保证解析所有动态调用。

完整清单的引用校验失败时，纠错提示会在预算内列出已核实的位置。编辑模式下，已读文件和仅命中搜索的路径并存时，提示会列出最多 5 个尚无文件标识的路径。模型仍需通过 `read_file` 读取相应目标才能提议修改。

模型请求可将 `read_file`、`list_files` 的单一 `path` 转为 `query`，并将纯数字的起始行和行数转为整数后按原范围检查。冲突字段或非法数值仍会使整批请求失效，MCP 参数契约不变。

工具调用先校验整批结构，再校验每项参数。首次纠正 `TOOL_BATCH` 后，如果列表通过校验，插件可以再指出 `TOOL_ARGUMENTS` 的具体位置与要求。首次纠正的是参数时，必须执行过新工具才允许再次纠正参数。这两条路径共用一次额外机会，至少要有两轮余量，供模型请求工具和提交最终回答。重复返回无效列表、没有进展的重复参数错误、未知工具均不会获得额外机会。上限仍为每任务六轮、每轮五个工具，所有请求均计入预算。

[48 题模型与推理强度对比](../benchmarks/agent-48-v3/README.md)包含 Codex 修复前后对照、缓存核验和七组配置的原始成绩。

### 0.5.3 错题复测

[20 个失败组合的真实复测](../benchmarks/agent-48-v3/recheck/README.md)保留每个模型、档位和题号的首轮结果，补充修复后的单题验证单列。可以重复传入 `--case` 精确选择同一配置下的错题。

每轮 `outputLimit` 记录申请的输出上限，实际输出取 `usage.output`。上限受任务、推理强度、输入余量、半个上下文窗口和已知服务限制约束。只有明确耗尽输出且尚未展示正文时，才可能丢弃不完整回复并增大上限重试一次，记作 `OUTPUT_LIMIT`。预算预检按新的上限重新计算，已发生的费用一直计入本题。

提案原文不匹配、纯修改引用未分配的 ID、Java 静态检查发现新错误、Python 缺少同包示例中的导入分别记录为 `EDIT_ANCHOR`、`UNREAD_SOURCE`、`JAVA_DIAGNOSTIC`、`PYTHON_IMPORT`，与格式和引用问题共用一次纠错机会。纠错和扩容都受原有六轮上限约束。未通过校验的提案不会写入，也不会作为纠正指令发回。

Python 同包示例在原有 12 行、约 240 token 的上限内保留片段调用或访问的显式单项导入。只有目标已完整读取且示例已提供给模型时，才检查修改中新用到的示例名称。发现缺少绑定的调用或模块访问时，要求模型补充导入或改用其他实现。遇到通配符导入、已有定义等不确定情况时跳过。该检查不运行 Python，也不做全项目名称解析。

Java 检查只分析已完整读取的小型修改，限 12 份 Java 源码，原文和修改后各不超过 65,536 字符。使用 JDK 在内存中分析，不加载项目类路径、生成字节码或运行候选代码。原文有错误或运行时缺少编译器时跳过。遇到无法解析的名称，只有在 `java.base` 中找到唯一导出的候选类型、且在内存中试加一条导入后整组源码通过检查，才将缺少的导入提示给模型。插件不会把试加的导入写入文件。隔离评测仍独立编译并运行隐藏测试，判分结果不反馈给模型。

### 历史对照与回归命令

[0.5.2 三平台对照](../benchmarks/providers-36-v2/README.md)记录 10 组真实模型调用、每组 36 道题，包含分项结果、延迟与费用来源。

[0.5.1 OpenRouter 对照](../benchmarks/openrouter-0.5.1/README.md)包含五个已验证模型在相同 12 道题上的结果。

[0.4.10 与 0.5.0 的 DeepSeek 对照](../benchmarks/deepseek-0.5.0/README.md)固定同一模型和题库，提供两个版本的逐题报告。下载代码后可以直接复查，过程不调用模型。

```bash
python3 -B scripts/compare-evals.py --fail-on-regression --fail-on-cost-regression \
  benchmarks/deepseek-0.5.0/baseline.json benchmarks/deepseek-0.5.0/candidate.json
```

[OpenRouter 36 题实测基准](../benchmarks/openrouter-36-v1/README.md)收录了 DeepSeek、Qwen、Kimi 和 GLM 的逐题结果、耗时与费用。可直接用报告中的单模型 JSON 作为下次回归的第一组。

```bash
python3 scripts/compare-evals.py --markdown build/eval/comparison.md \
  build/eval/baseline.json build/eval/candidate.json
```

只比较题集版本、题号、重复次数和实测或回放模式相同的结果。对比不同模型时尽量固定其他条件。首组为基线，加 `--fail-on-regression` 可检查基线通过的同题同次是否退步。报告分币种列出用量、首段延迟中位数、总耗时 P95、平均轮次和平均成本。每次成功成本按总费用除以通过次数计算，包含失败成本。提前停止时不报告完整通过率。

用 `--fail-on-cost-regression` 检查每次成功成本。服务、模型、思考深度、轮次上限、币种和手动单价必须相同。对比前还需核实参考价是否变化。可同时开启两项回归检查，单题退步和成本上升都会触发失败。

输入命中率按全部命中输入除以全部输入计算。命中部分仍占用上下文。侧栏的读取预计节省以普通输入和命中输入的单价差计算，不包含可能的缓存写入费。任务费用已考虑命中价时，无需再减去预计节省。

正常完成返回 0，评测存在失败题或启用检查后发现回归返回 1，参数或报告无效返回 2，已保留报告的中断批次或开启成本检查后费用不足以判定返回 3。认证等启动错误会显示原因并以非零状态退出。

## 区分代码定位与模型表现

基础卷的 8 道定位题覆盖 Python、Kotlin 和 Java。离线回放按题目提供的符号名请求 `find_symbol` 和 `find_references`，从 IDE 实际返回的匹配行生成引用，跳过标有 `[import]` 的导入行。判分器独立检查来源和全部行号。旧回放直接使用题库行号，不能验证检索是否查全。真实模型评测没有使用这段回放逻辑。

离线回放能验证给定符号名时的检索和判分，不能衡量模型能否自行选择工具、理解需求或生成正确实现。编辑回放仍使用参考修改。运行 `./scripts/smoke.sh` 可另外检查索引未完成、注释和字符串、长行、同一行声明与调用、密集引用及跨文件结果截断。

## 0.4.2 纠错回归

2026-12-28 在隔离 PyCharm 中使用相同的题集和判分器进行本地回放。每个任务遇到检索参数错误、无法核实的引用或未按协议返回的编辑回复时，合计最多一次纠正请求，计入原有轮次和预算。未知工具和不安全的文件提案会直接被拒绝。每轮的 `issue` 记录校验类别，不保存被拒绝的回复。

以下对照给每道题注入一次错误，后续由模拟服务返回预设正确响应。它检验插件能否发现错误、保留上下文并接受修正结果。真实模型可能再次返回错误，本次没有复测线上通过率。

| 模拟故障 | 0.4.1 通过 | 0.4.2 通过 |
| --- | ---: | ---: |
| 定位题引用未读的第 999 行 | 0/8 | 8/8 |
| 重命名、移动与组合题首次读取从第 0 行开始 | 0/10 | 10/10 |
| 修复和建测试题只返回文字，未给出提案 | 0/18 | 18/18 |

0.4.2 在正常回放中发出 100 次本机请求，在上述故障回放中发出 136 次，工具执行次数相同。另测故意持续返回错误的 `faulty` 样例，36 题均未通过。缺少计费信息时仍按预算规则停止，未回报的费用保持未知。

可运行 `./scripts/smoke.sh` 复查[纠错和安全边界](../tests/smoke/Agent.kt)。运行 `./scripts/eval.sh --replay scripted --replay faulty` 可复查正常和持续错误两组响应，预期退出码为 1。

## 0.4.1 本地验证

2026-12-28 在隔离 PyCharm PY-263.9005.85 中完成。以下是固定响应的判分器和执行流程验证，不能作为商业模型的准确率、耗时或费用数据。

| 离线参数 | 观察结果 |
| --- | --- |
| 默认 | 36/36 通过，平均 2.78 轮 |
| `--replay scripted --replay faulty` | 正例 36/36，刻意错误的反例 0/36，返回 1 |
| 上述双模型加 `--budget 0.014` | 第 7 次模拟请求后停止，保留已测记录，返回 3 |
| `--replay unmetered --budget 1` | 首轮缺少用量，费用未知，停止后续请求，返回 3 |
| 小样本四题，3 轮上限，重复 2 次 | 8/8 通过，工具执行 24/24 成功 |

- 单独检查 36 份预设参考答案。24 份 Python 样例通过语法和导入检查，其中 4 道建测试题的预设断言通过。5 份 Kotlin 和 7 份 Java 样例编译通过。这项检查只使用仓库内的参考答案。
- 24 项命令行和报告检查通过，涵盖预算、凭证输入、回归判定、币种校验、部分报告及禁止覆盖。
- 317 项离线检查通过，包含百炼 32K、128K 和 1M 档位的边界。PyCharm 中 79 项图形和 48 项无界面检查通过。两组 IDE 检查有重叠。图形检查包含浅色和深色侧栏、320/400/480 像素宽度及新服务配置。
- 签名包通过 AI-262.10968.63.2623.17261753、IU-263.9005.84、PY-263.9005.85 的 Plugin Verifier 检查。保留行内补全 ManualCall 实验性 API 及后两款 IDE 的 openFile 弃用警告。仅在 PyCharm 执行功能回归。
- `python3 -B tests/eval/test_catalog.py` 覆盖无密钥、无权使用某个指定模型和认证失败。图形测试核对密钥目录中没有原模型时，选择器保持未选中，不会自动换用其他模型。
- OpenRouter 账号目录已用真实密钥验证。小样本运行包含两个模型、每个模型四题，22 次请求均获得服务商费用。百炼目录使用模拟响应验证。
