# CodeTwill 0.4.2 评测与计价

日常问答和编辑在回答下方点「用量」，可查看每轮用量、费用来源、耗时和检索记录。**批量评测在单独的 PyCharm 沙箱中运行**，只使用仓库内的合成样例。评测入口随源码提供，日常使用插件不需要安装评测工具。

## 第一次运行

在 macOS 上按 [SDK 构建说明](../README.md#本机-sdk-构建)运行 `./scripts/build.sh`，准备 PyCharm 和 Python 3。双击 [benchmark.command](../scripts/benchmark.command)，也可从仓库根目录运行 `./scripts/benchmark.command`。

| 菜单 | 用途 | 模型推理请求数 |
| --- | --- | --- |
| 1 只查模型和价格 | 查看模型 ID 和当前时段、1024 输入 Token 对应的每百万 Token 输入与输出单价 | 0 |
| 2 小样本 | 定位、重命名、边界修复、创建测试各一题，建议首次使用 | 每个模型最多 12 次 |
| 3 全部 36 题 | 每道题最多 6 轮，按题轮流运行所选模型 | 每个模型最多 216 次 |
| 4 离线回放 | 用固定响应验证整条流程，无需密钥 | 0 次外部推理 |

1. 先选 `1`，再选 `1` 百炼或 `2` OpenRouter。百炼使用北京地域的通用 API Key，请勿使用 [Coding Plan 专属密钥](https://help.aliyun.com/zh/model-studio/coding-plan-faq)。OpenRouter 查询也需要普通推理密钥，使用 [账号目录](https://openrouter.ai/docs/api_reference/models) `GET /api/v1/models/user`，只展示当前密钥返回的文本模型。没有密钥、认证失败或列表为空时停止。
2. 准备进行可能收费的评测时，重新打开入口，选择 `2` 或 `3`。在终端隐藏输入对应平台的 Key，输入多个模型序号，例如 `2,5`。确认任务总量和最大请求数后输入整批预算。预算留空会取消云端评测。
3. 结果保存在 `build/eval/`，打开最新的 `.md` 阅读比较表，同名 `.json` 保留每轮测量数据。报告不保存密钥、提示词、模型原文或工具参数。

OpenRouter 批量实测会在推理前检查所有 `--model` 参数。只要一个模型不在当前目录，整批都不会开始。手填单价也不能跳过校验。目录反映当前密钥的筛选结果，不能保证实时余额、区域或上游服务可用性。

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

- `--model` 可重复或用逗号分隔。可省略以交互选择。`--case` 可重复，省略时评测全部 36 题。`--repeat` 范围为 1 至 100。`--max-rounds` 范围为 1 至 6。`--effort` 需所选模型都支持。
- 云端实测必须指定预算，交互方式可在运行时输入。单模型可同时指定 `--input-rate`、`--output-rate` 和可选的 `--cached-rate`，均按百万 Token 计。多模型实测自动定价。Ollama 不强制预算，无定价时费用未知。
- `--output` 必须是 `build/eval/` 目录下未使用的 `.json` 文件名。未指定时按时间取名。同名 Markdown 已存在也会拒绝覆盖。

## 费用如何计算

| 来源 | 适用范围 |
| --- | --- |
| 服务商报告 | 优先取 [OpenRouter 使用量](https://openrouter.ai/docs/cookbook/administration/usage-accounting)的 `usage.cost`，包括明确返回的零费用 |
| 自定义单价 | 仅覆盖估算。IDE 在「更多 → 自定义模型单价…」配置，清空恢复自动计价。命令行单独指定 |
| 目录估算 | 解析[百炼模型目录](https://help.aliyun.com/zh/model-studio/list-models)的价格区间与时段，或 [OpenRouter 账号模型目录](https://openrouter.ai/docs/api_reference/models)的每 Token 单价、上下文阶梯及 UTC 时间段。IDE 目录缓存 15 分钟 |
| 参考估算 | 仅适用于已识别的官方 [DeepSeek](https://api-docs.deepseek.com/quick_start/pricing/) 和部分 [OpenAI](https://developers.openai.com/api/docs/pricing?latest-pricing=standard&latest-pricing-expanded=true) 文本模型。参考价核对日期为 2026-12-28，模型和有效范围见 [Tariffs.kt](../src/main/kotlin/dev/luke/assistant/providers/Tariffs.kt) |

按单轮的未命中输入、缓存命中输入和输出分别乘单价再求和。无独立缓存价时统一按普通输入计。若缓存价不同且缺少命中用量，或缺少其他必要信息，该轮估算为未知。某轮无费用时整题费用未知，报告仅在覆盖完整时显示总费用与均价。明确为零的价格和未知价格分开处理。

[百炼阶梯计价](https://help.aliyun.com/zh/model-studio/model-pricing)按十进制换算，1K 为 1,000 个 Token，1M 为 1,000,000 个 Token。若第一档上限为 32K，输入 32,001 个 Token 时，整笔请求按第二档单价估算。

百炼按响应结束时刻估算，其他服务按请求开始时刻估算。北京时间分时规则仅覆盖已配置时段与 [2026 年](https://www.beijing.gov.cn/zhengce/zhengcefagui/202511/t20251104_4258873.html)、[2027 年](https://www.forestry.gov.cn/lyj/1/szxx/20261105/695102.html)假期。跨时段、路由差异、免费额度、折扣、非文本附加费和价格变动都可能影响最终账单。

**预算是本机的预检查，无法保证账户扣费上限。** 所有模型、题目和重复次数共用一份预算。每轮发送前按消息字节数加格式余量、无缓存命中和完整输出上限预估，可能提前停止。完成后按返回费用或估算更新已知花费。无可用预估价、剩余额度不足或无法核算本次费用时停止后续推理并保留已测记录。需要严格限制支出时，请同时在服务商侧限制额度。

## 题目与判分

每次运行创建独立的 IDE 配置、索引和包含 17 个 Python、Kotlin、Java 源文件的两模块项目。每题从空会话、零附件、无当前文件开始，经过实际的工程检索、工具调用与提案校验。题目和参考答案放在工程外。仅检查内存提案，不写入业务项目，不执行生成的代码。

| 分组 | 数量 | 判分条件 |
| --- | ---: | --- |
| locate | 8 | 引用定义和所有调用的相对路径与行号，排除导入行 |
| rename | 6 | 同步替换声明与关联调用，检查文件范围与最终文本 |
| fix | 14 | 修复指定边界、单位换算和条件逻辑，保留其余文本 |
| test | 4 | 在指定路径创建符合要求的测试，按非空行比较 |
| path | 2 | 移动或重命名文件，保持内容并更新导入 |
| combined | 2 | 完成两项相关改动，包括重命名与修正重试边界 |

[题库](../tests/eval/suite.py)、[样例源码](../tests/eval/fixtures/)和[判分器](../tests/eval/Evaluation.kt)共同决定题集版本。严格比较会拒绝某些语义等价的实现。工具执行成功表示调用没有抛错，检索是否命中以及最终结果是否正确由任务判分反映。

## 对比和回归

[OpenRouter 36 题实测基准](../benchmarks/openrouter-36-v1/README.md)收录了 DeepSeek、Qwen、Kimi 和 GLM 的逐题结果、耗时与费用。可直接用报告中的单模型 JSON 作为下次回归的第一组。

```bash
python3 scripts/compare-evals.py --markdown build/eval/comparison.md \
  build/eval/baseline.json build/eval/candidate.json
```

只比较题集版本、题号、重复次数和实测或回放模式相同的结果。对比不同模型时尽量固定其他条件。首组为基线，加 `--fail-on-regression` 可检查基线通过的同题同次是否退步。报告分币种列出用量、首段延迟中位数、总耗时 P95、平均轮次和平均成本。每次成功成本按总费用除以通过次数计算，包含失败成本。提前停止时不报告完整通过率。

正常完成返回 0，评测存在失败题或开启回归检查后发现退步返回 1，参数或报告无效返回 2，已保留报告的中断批次返回 3。认证等启动错误会显示原因并以非零状态退出。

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
