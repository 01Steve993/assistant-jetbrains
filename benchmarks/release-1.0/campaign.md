# 单次四组对照操作说明

这份说明只用于本地评测。安装包不包含评测器、样本、Java 测量代码、评测账户或额外服务。[对照协议](README.md)和[任务目录](cases.md)在实测之前冻结。按已确认的 4 美元预算完成一次[真实运行和费用核对](results.md)。

## 测试条件

- 同一台机器上使用两份独立的 SDK ZIP，共享隔离 PyCharm 版本、模型目录和任务顺序。第一组固定 Kimi K3.2 Flash 默认档，另一组通过各版随包的 `Config.decide` 选择。两版均无内置校准，评测器不添加外部校准，不从验收题学习。指定目录只包含 OpenRouter 的 Kimi、GLM 及 DeepSeek，不能推断另外的服务或整个目录的效果。
- 先依次执行 36、12、16 题三个回归块对，再进行 [72 题](cases.md)的三个独立试次。每对有两个区块，轮换哪一版先开始。每个区块内部交错运行固定和自动，奇偶试次轮换首发顺序，自动任务相对固定组错开五题。默认并发 4，最多六轮。每个任务创建新的助手实例，不共享响应、回放或改后文件。模型服务仍可能共享提示缓存。
- 评测器只交给助手两版共有的提案接口。隐藏测试在独立进程判分。验收中的测试纠错模拟已知首个反例，助手可检索公开测试。插件执行命令、修复再验证、确认与撤销由三款 IDE 的[另一路检查](offline.md)覆盖。表里的端到端时长不含外部判分、IDE 进程启动、目录预检、人工确认和项目命令执行。
- `tests/eval/BudgetProbe.java` 是评测专用的 JDK 测量点。仅 `--compare-auto` 的隔离 JVM 通过 `-javaagent` 在内存中为两个版本的 `RequestBudget` 增加观察回调。记录请求预留及结算次数，问答还把预算裁剪后的代码逐行匹配到可见样本。只输出被要求且核对成功的行位置。观察器不取请求头，不保存输入或答案，不替换模型结果，不放宽原插件对回放的限制。缺少观察点、计数不一致、真实费用缺失时停止。每个真实区块开始时强制刷新目录，随后每启动 32 个任务或满两分钟，在下一个任务前再次刷新。触发停止后，其他任务保留在途请求结算，不再预留下一轮。两版磁盘 ZIP 和 JAR 不改写。测量点本身可能产生少量耗时。
- 本机只保留合成工程的评分数据、匿名数值、候选模型、受控题号和已核实的合成源码位置。打包报告排除凭据、原始响应、具体账户累计值和本机路径。原始起止累计额仅供本地对账。测试程序、样本与输出目录均须由评测者控制。

## 离线操作

在项目根目录使用 `scripts/sdk.sh` 定义的本机工具链，默认读取 `build/v1/dist/` 下的基线与候选 ZIP。也可以在准备和执行时用 `--old`、`--new` 指定相同的原件。基线锁定归档指纹，同版本新打包的 ZIP 不能冒充原件。

```bash
source scripts/sdk.sh
export JAVA_HOME KOTLINC
python3 -B -m unittest discover -s tests/eval
python3 -B scripts/release_eval.py prepare local-dry
python3 -B scripts/release_eval.py run local-dry
python3 -B scripts/release_eval.py audit local-dry
```

`prepare` 离线写入 `build/eval/local-dry/manifest.json`，包括构建、执行器、题目与判分承诺值。未指定目录快照时使用三个模拟候选。两条路径共享模拟余额。`run` 要求新批次名，已开始或已产生结果的批次不会重发。`audit` 重新核对既有结果，不连接模型，请保留 `build/eval/` 下对应原件与分块流水。模拟结果的真实放行字段始终为空。

检查并发中断时，指定基线归档，在干净输出目录执行下列离线用例。该故障用例应以中断状态退出，报告的 `stopReason` 为 `service_interrupted`。四个已发送任务各结算一次，没有第二轮调用。

```bash
CODETWILL_TEST_ZIP=build/v1/dist/rollback-0.6.0-6e53423.zip \
  bash scripts/eval.sh --compare-auto --replay dropped-first --replay mirror \
  --case rename --case rename-email --budget 1 --parallel 4 --output build/eval/interruption.json
```

## 只读目录和预算

模型凭据仅使用临时环境中的 `CODETWILL_EVAL_KEY`。请勿把密钥写进命令行、源码、日志或报告。目录命令只获取数据，不试调用所有模型。以下示例使用新文件名。

```bash
old=build/v1/dist/rollback-0.6.0-6e53423.zip
new=build/v1/dist/codetwill-1.0.0.zip
pool=moonshotai/kimi-k3.2-flash,z-ai/glm-5.4,deepseek/deepseek-v4.1-flash-1214
CODETWILL_TEST_ZIP="$old" bash scripts/eval.sh --live openrouter --list-models --save-catalog --model "$pool" --output build/eval/price-old.json
CODETWILL_TEST_ZIP="$new" bash scripts/eval.sh --live openrouter --list-models --save-catalog --model "$pool" --output build/eval/price-new.json
bash benchmarks/release-1.0/estimate.sh build/eval/price-old.json build/eval/price-new.json "$old" "$new"
```

- [预估程序](estimate.py)用[各包的实际策略](Forecast.kt)，仅输入提示、公开历史、附件数量及聚焦状态。外部统计按题型挑选历史任务的完整请求明细。固定组回归题参考 `agent-64-v4/full-recheck/after`，独立题只采用 `routing-v1/dev.json` 的 72 条默认档记录，自动按 `routing-v2/dev.json.gz` 中同档的 DeepSeek 档位。历史任务族用相近类别映射。平均情景按记录的缓存和当前费率重新计算，包含失败与重试，没有用此次模型得分。
- 压力情景合入 `routing-v4` 和 `routing-v5` 同类任务的高强度样本，输入增加 50%，输出增加 25% 并按本批初始或扩容上限约束，假设无缓存。每组每类按单题费用第 95 百分位外推，属于压力假设，不是整批账单的置信上限。预测不会强行改变路由。若预演不再匹配模型或出现待升级候选，停止并重新核对。
- [只读快照与预算估算](forecast.json)显示两版均从同样三个候选中选择了 OpenRouter 的 DeepSeek V4.1 Flash。每个自动组 280 次作答预期为关闭 86 次、低 129 次、高 65 次。固定组初始输出上限 8,192，自动为 4,096、8,192 或 16,384，窗口 32,768。预估约 0.99 美元，压力情景约 2.72 美元。单次模型请求发生前按实际输入字节和全输出无缓存预留。本次整批停跑点设为 4 美元。预检不能保证最终扣费上限。
- [OpenRouter 的密钥接口](https://openrouter.ai/docs/api_reference/limits)可核对单个密钥的用量差额与密钥上限，不能由此推导整个账号余额。按[服务逐次返回的费用](https://openrouter.ai/docs/cookbook/administration/usage-accounting)核销，其他调用和记账延迟可能造成差异。权限变化、模型缺失、价格变化、断流、费用不明、配额或预算不足均停止。中断时不要自动用新批次补考。

前期旧题诊断约 0.08756 美元，单独记录，不计入本批估算、实测费用或每次成功成本。回环演练的费率、用量和金额都是模拟值，不产生模型费用。

## 真实运行与审计

只有确认整个活动的预算后才执行真实运行。准备步骤指定 `--catalog build/eval/price-old.json build/eval/price-new.json --budget <确认金额>`。核对新批次清单，使用同一批次的 `run <批次名> --live <清单的完整 SHA-256>`。不用此参数不会启动真实活动。每个分块的预留仅使用前一块结余，向下取到八位小数。执行结束后 `report/` 包含配对 CSV、摘要、Markdown、冻结清单与 12 份压缩报告。

质量按题三次至少两次和三次全部通过分别计算，全体和高风险都需不下降。新版同模式可比的任务耗时 P95 不能超过旧版的 1.2 倍。D 相对 B 还需每次成功费用下降至少 10% 才能支持保质节费的说法。关键任务的回归、权限问题、越界写入、误报成功等须额外复核，单个统计字段不能批准发布。
