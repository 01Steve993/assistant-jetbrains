# GPT-5.3 Codex 与 10 组历史配置的实测对比

2026-12-31 · CodeTwill 0.5.3 · OpenAI Responses API · `gpt-5.3-codex` · `low`

**Codex 通过 34/36（94.4%），28 道编辑题全部通过。** 这次新增的 36 题估算花费 0.2840145 美元，在 11 组配置中总分排第 4，费用最高。复用了[上轮 10 组结果](README.md)，未重新请求其他模型。

- **优先考虑成本**，DeepSeek 直连 Flash 通过 35 题。Codex 多通过一道新建测试题 `test-login`，少通过两道定位题，整卷费用约为它的 65 倍。
- **在 OpenAI 内选择**，Codex 覆盖了 GPT-5.4 mini 和 GPT-6 Luna 通过的所有题，分别多通过 9 题和 7 题。与 mini 相比，优势来自 6 道定位、2 道重命名和 1 道组合编辑，整卷费用是它的 5.67 倍。
- **只比较 28 道编辑题**，Codex、OpenRouter 上的 GLM 5.4 和 DeepSeek V4.1 Flash 都拿到满分。三者这部分的费用依次为 0.204768、0.084766 和 0.008893 美元。题目难度不足以区分它们在复杂工程中的能力。

## 同卷成绩与费用

按通过数降序，同分按费用升序。时间单位为秒，首段和整题分别取各题首段返回、任务结束的中位数。金额均为美元，每通过一题的成本含失败开销。点击服务名可查看原始记录。

| 服务 | 模型 ID | 通过 | 定位 | 编辑 | 首段 | 整题 | 全卷费用 | 每通过一题 |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| [DeepSeek](deepseek.json) | `deepseek-flash` | 35/36 | 8/8 | 27/28 | 0.36 | 1.18 | 0.004369 | 0.000125 |
| [OpenRouter](openrouter-b.json) | `moonshotai/kimi-k3.2-flash` | 35/36 | 8/8 | 27/28 | 2.30 | 5.49 | 0.035248 | 0.001007 |
| [OpenRouter](openrouter-a.json) | `z-ai/glm-5.4` | 35/36 | 7/8 | 28/28 | 2.45 | 6.64 | 0.107073 | 0.003059 |
| [OpenAI](codex.json) | **`gpt-5.3-codex`** | **34/36** | 6/8 | **28/28** | 1.29 | 4.95 | **0.284014** | 0.008353 |
| [OpenRouter](openrouter-b.json) | `qwen/qwen4-35b-a3b` | 29/36 | 4/8 | 25/28 | 1.06 | 3.44 | 0.004938 | 0.000170 |
| [OpenRouter](openrouter-c.json) | `deepseek/deepseek-v4.1-flash` | 28/36 | 0/8 | 28/28 | 1.46 | 3.85 | 0.010591 | 0.000378 |
| [OpenAI](openai.json) | `gpt-6-luna` | 27/36 | 1/8 | 26/28 | 0.80 | 2.13 | 0.006364 | 0.000236 |
| [DeepSeek](deepseek.json) | `deepseek-v4-pro` | 26/36 | 0/8 | 26/28 | 0.86 | 2.72 | 0.015626 | 0.000601 |
| [OpenAI](openai.json) | `gpt-5.4-mini` | 25/36 | 0/8 | 25/28 | 0.75 | 2.09 | 0.050050 | 0.002002 |
| [OpenRouter](openrouter-c.json) | `deepseek/deepseek-v4-pro` | 25/36 | 2/8 | 23/28 | 1.37 | 5.36 | 0.078048 | 0.003122 |
| [OpenRouter](openrouter-a.json) | `qwen/qwen3-coder-next` | 20/36 | 3/8 | 17/28 | 1.22 | 4.08 | 0.007240 | 0.000362 |

OpenRouter 使用服务商返回的费用，OpenAI 和 DeepSeek 直连按相应评测时的参考价估算。不同平台缓存命中、定价及网络路径均可能影响结果，实际扣费以各平台账单为准。

## Codex 的两道失分题

| 题号 | 要求 | 观察到的情况 |
| --- | --- | --- |
| `stock-sites` | 定位 `available` 的定义和调用 | 第 1、3 轮的工具列表未通过校验，第 2 轮执行了 `find_symbol`。任务以 `invalid_tool` 停止，没有完成回答。 |
| `retry-sites` | 定位 `canRetry` 的定义和调用 | 搜索后完成了回答，引用未通过精确比对。标准位置为 `data/Limits.java:4` 和 `app/Worker.java:7`。报告未保存回答正文，无法进一步区分格式问题和位置错误。 |

8 道定位题的首轮都触发了 [`TOOL_BATCH` 校验](../../src/main/kotlin/dev/luke/assistant/context/AssistantTask.kt)，加上 `stock-sites` 第 3 轮，共 9 次。这些轮次没有执行本地工具，模型仍返回了用量，合计 0.03399725 美元，占全卷 **12.0%**。这是相关请求的开销，修正协议后能节约多少还需要复测。实际执行的 101 次本地工具调用均成功。

## Codex 的用量与耗时

| 类别 | 通过 | 模型请求 | 费用（美元） |
| --- | ---: | ---: | ---: |
| 代码定位 | 6/8 | 24 | 0.07924700 |
| 跨文件重命名 | 6/6 | 12 | 0.04826500 |
| 修复错误 | 14/14 | 28 | 0.09241050 |
| 新建测试 | 4/4 | 8 | 0.02970275 |
| 重命名或移动文件 | 2/2 | 4 | 0.01576575 |
| 组合编辑 | 2/2 | 4 | 0.01862350 |

80 轮都有用量。按 [OpenAI GPT-5.3 Codex 的公开价格](https://developers.openai.com/api/docs/models/gpt-5.3-codex)，每百万普通输入、缓存命中输入、输出 Token 分别为 1.75、0.175 和 14 美元。实际输入 53,718 Token，缓存命中 0，输入费用 0.0940065 美元。输出 13,572 Token，费用 0.190008 美元，占全卷 66.9%。逐轮复算与插件记录一致。平均每题 0.007889 美元，含两道失败题，不含此前 4 题预跑。

任务累计耗时 194.495 秒，首段中位数 1.288 秒，整题中位数 4.9505 秒，整题 P95 为 9.876 秒。首段可能是工具请求，不能据此推断用户看到最终回答的时间。

## 比较范围

主表 11 组使用同一[题库](../../tests/eval/suite.py)和 [PyCharm 沙箱判分规则](../../tests/eval/Evaluation.kt)。已核对题集指纹、36 个题号、顺序和分组。每题独立运行 1 次，最多 6 轮，固定模型，无手动附件。只核验来源、路径行号及内存中的修改提案，未编译或执行生成的代码。严格文本匹配可能拒绝其他有效解法，单次相差 1 题不足以判定模型优劣。

三批运行均使用 `PY-263.9005.85`。OpenRouter 使用 0.5.1 和服务默认推理档，早期直连组使用 0.5.2 测试构建和 `none`，本次 Codex 使用 0.5.3 和 `low`。接口、构建和推理档均有差别，成绩反映整组配置的表现。

<details>
<summary>更早的 6 组完整评测，单列供参考</summary>

[OpenRouter 0.4.1](../openrouter-36-v1/README.md) 与 [DeepSeek 版本对比](../deepseek-0.5.0/README.md) 也使用相同题集。部分旧报告缺失费用，表内仅计有记录的题目。4 题和 12 题的小样本未参与排名。

| 版本 | 服务和模型 | 通过 | 已知费用（美元） | 费用覆盖 |
| --- | --- | ---: | ---: | ---: |
| 0.4.1 | [OpenRouter](../openrouter-36-v1/deepseek.json) `deepseek/deepseek-v4.1-flash` | 23/36 | 0.011575 | 35/36 |
| 0.4.1 | [OpenRouter](../openrouter-36-v1/glm.json) `z-ai/glm-5.3-flash` | 28/36 | 0.017648 | 36/36 |
| 0.4.1 | [OpenRouter](../openrouter-36-v1/kimi.json) `moonshotai/kimi-k3.2-flash` | 31/36 | 0.030463 | 36/36 |
| 0.4.1 | [OpenRouter](../openrouter-36-v1/qwen.json) `qwen/qwen4-35b-a3b` | 23/36 | 0.005484 | 33/36 |
| 0.4.10 | [DeepSeek](../deepseek-0.5.0/baseline.json) `deepseek-flash` | 32/36 | 0.006413 | 36/36 |
| 0.5.0 | [DeepSeek](../deepseek-0.5.0/candidate.json) `deepseek-flash` | 34/36 | 0.004524 | 36/36 |

</details>

在仓库根目录可离线重新汇总主表各组的指标和逐题判分。

```bash
python3 -B scripts/compare-evals.py \
  benchmarks/providers-36-v2/codex.json \
  benchmarks/providers-36-v2/openrouter-{a,b,c}.json \
  benchmarks/providers-36-v2/deepseek.json \
  benchmarks/providers-36-v2/openai.json
```
