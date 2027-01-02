# CodeTwill 1.1 路由回归验收

沿用 1.0 已测的 72 道 release 题。Kotlin、Java、Python 各 24 题，每种语言包含六类任务，普通和高风险各半。这是重复回归，不能作为新盲测。开发卷只用于核对随包校准和历史预算。旧版成绩、模拟回复、之前的失分题复测均不进入本次实测分母。

每个服务独立比较固定组与随包 Auto。两组共享同一服务、账号、目录、工程和判分器。固定组每轮锁定下表的模型及档位。Auto 按实际 `Config.decide` 选择可用模型和档位。每题三次新会话，交错执行，合计 1,296 次主作答，单次最多六轮。

|服务|固定档|Auto 还能选择|
|---|---|---|
|DeepSeek 直连|`deepseek-v4-pro` 高|`deepseek-flash`|
|OpenAI 直连|`gpt-5.3-codex` 中|`gpt-5.4-mini`|
|OpenRouter|`moonshotai/kimi-k3.2-flash` 默认|`z-ai/glm-5.4`、`deepseek/deepseek-v4.1-flash-1214`|

## 离线操作

在仓库根目录使用 macOS 的本地 SDK 和隔离 PyCharm。选定同一个 1.1.0 SDK ZIP。以下命令仅生成或核对清单，记录 ZIP、JAR、随包策略、原题与工程、判分器、运行环境和候选配置的摘要。清单不含答案、用户项目或凭据。

```sh
zip=build/distributions/assistant-1.1.0.zip
python3 -B scripts/acceptance.py prepare local-11 --zip "$zip"
python3 -B scripts/acceptance.py verify local-11 --zip "$zip"
python3 -B -m unittest discover -s tests/eval -p 'test_acceptance_*.py'
```

如需演练，沿用刚创建的离线批次。回环服务器仅监听本机，两个模拟候选由脚本响应。批次中的服务名称用于分组。合成费用与用量不代表服务价格或实际模型表现，实测门槛始终为 `null`。

```sh
CODETWILL_TEST_ZIP="$zip" bash scripts/eval.sh --acceptance run local-11 --zip "$zip"
python3 -B scripts/acceptance.py audit local-11 --zip "$zip"
```

`build/eval/local-11/` 保存清单、九份区块记录和对应回执。离线审计重新核对逐轮费用、预算余额、题次、真实换模标记、分叉前缀与判分证据，输出 `summary.json`。一旦启动，不能覆盖或补考。缺失回执、跨批次记录、判分未完成、流中断、环境或价格漂移都会阻止结论。中断后的 `settledBlocksUSD` 只含已完整核销的块，未完成批次的总额保留未知。

## 费用和授权

`python3 -B scripts/acceptance_budget.py build/eval/local-11 --zip "$zip"` 只读取历史材料。若有原直连 72 题汇总，可附加 `--direct-summary` 和本机 CSV 路径。直连固定组使用开发卷的历史参考金额，自动组来自同批汇总。OpenRouter 使用 1.0 路由回归的逐题记录。缺少历史数据时保留未知。主对照历史估算不含实际换模才产生的原模型续跑，不能限制服务商扣费。

实测必须单独授权。仅在获准查询账户目录后，才用原有的 `scripts/eval.sh` 配合 `--list-models --save-catalog` 获取三份专用目录。每个服务先列上表的固定模型，再按表中顺序列出其余候选。准备独立批次时传入 `--catalog` 后跟 DeepSeek、OpenAI、OpenRouter 三个文件，以及 `--budget` 指定本批美元上限。没有目录的离线批次不能改成实测。

实测启动要求同一安装包、完整的清单指纹 `--live` 和单独核对的原金额 `--confirm-budget`。仅从临时环境读取对应的 `CODETWILL_ACCEPTANCE_DEEPSEEK_KEY`、`CODETWILL_ACCEPTANCE_OPENAI_KEY` 和 `CODETWILL_ACCEPTANCE_OPENROUTER_KEY`。每个隔离实例只收到所属服务的评测凭据。不得将密钥放在参数、清单或报告中。先复核全部服务的授权目录，再按块保留前序费用，逐轮预留并结算。OpenRouter 必须有服务回报的金额，直连必须有完整用量和可复算的参考价。二者在报告中区分。价格未知、预算不足或目录变化时停止，不能自动换其他模型或另开批次追分。

## 判定

- 每个服务单独比较整体和预设的 36 道高风险题。通过次数、至少两次通过的题数、三次全过的题数均不得下降。整体每成功一次的成本至少降低 10%，端到端任务耗时 P95 至多为固定组的 1.2 倍。失败和重试计入对应策略的成本。零成功或费用不完整时，每成功一次的成本未知。
- `paired` 和 `pairedByLanguage` 给出 Auto 减固定组的通过率、多数通过率和全过率差。按原始项目聚类，同题三次与两组共同重采样 10,000 次，报告双侧 95% 百分位区间。高风险分层采用题库预设，独立于路由器预测。
- 仅在 Auto 实际换模后，才复用相同题次和完整失败前缀，比较继续原模型的结果。共享请求只计费一次，两条路径分别记录分叉后的费用。仅换模通过为挽回，仅原模型通过为损失。没有实际换模时，不能推断升级收益。额外续跑计入批次预算，不进入主作答分母或 Auto 的策略成本。
- 不跨服务合并模型成绩。端到端时间取插件任务执行时间，不含启动 IDE、人工审批或独立的测试进程。门槛不能替代兼容性、隐私和发布核验。
