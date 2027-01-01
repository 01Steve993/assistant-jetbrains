# 1.0.0 候选包的本机验收

测试使用合成项目和回环 HTTP 服务。IDE 操作、文档、原生 Diff、构建和测试进程实际运行，模型回复由本地脚本提供。以下数据只说明软件在本机的行为。模型质量、真实账单和实际用户采纳率需要不同的证据。

## 构建与安装包

| 对象 | SHA-256 |
|---|---|
| SDK ZIP 1.0.0 | `489142f307afd35a93a7a6108ce0ecfa8ccec9308b2ed01ecf68fb6952ad6cb4` |
| 包内 `Assistant/lib/assistant.jar` | `2690a4ebd5e9037bc2e222c243c1097e494bec3ccb73d99ed0504a899385db1d` |
| SDK ZIP 0.6.0 回退包 | `cf59a9549995da82f2cbc28a623ccc682bbbc86cef70927f20a8ed442dd55504` |

ID 为 `dev.luke.assistant`。本地包未经签名。核对了单 JAR 结构、完整性、描述文件、两个图标、资源、许可和版本。Gradle 构建单独验证，图形、无界面和性能测试均从指定的 SDK ZIP 提取插件。没有更新日常 IDE 或操作发布渠道。

- JDK 25、Kotlin 2.4.0、macOS。SDK `scripts/test.sh` 和 Gradle `offlineChecks` 均通过 1,004 项检查。Gradle `buildPlugin`、`verifyPluginStructure` 和 `verifyPlugin` 通过。离线 Gradle 环境首次缺少 CLI，使用核过 SHA-256 的 [Plugin Verifier 1.411](https://repo.maven.apache.org/maven2/org/jetbrains/intellij/plugins/verifier-cli/1.411/) 本地路径重新运行。SDK ZIP 另外单独运行 `check-plugin`。
- 三款均给出 Compatible。三处实验 API 使用均与 `InlineCompletionEvent.ManualCall` 有关。263 另提示 `FileEditorManager.openFile(VirtualFile, boolean)` 已弃用。262 和 263 提供的异步打开方法返回类型不同。保留两代都可用的调用并验证手动触发、打开审阅和关闭再审阅。未来 SDK 需重新检查。
- 用同一个隔离 PyCharm 配置的序列化状态演练 0.6.0 → 1.0.0 → 0.6.0。通过空配置、服务与档位、凭据标识、排除规则、两种模式的历史、用量、压缩标记和新增字段检查。内存摘要、命令参数和原始输出未写入历史。旧版可读并忽略新增字段。没有读取真实 PasswordSafe 密钥。见[回退步骤](../../docs/verification-1.0.md#安装与回退)。

## 隔离 IDE

| 实例 | 图形通过记录 | 无界面通过记录 | 界面截图 | 场景 |
|---|---:|---:|---:|---|
| Android Studio 262.10968.63.2623.17261753 | 168 | 113 | 49 | 多模块 Gradle 编译定位及 2 个 JUnit 用例、[跨段表格](android-studio-table.png) |
| IntelliJ IDEA 263.9005.84 | 167 | 113 | 49 | Kotlin 与 Java 引用、[可编辑计划](idea-plan.png)、结构操作与整批撤销 |
| PyCharm 263.9005.85 | 169 | 115 | 49 | 实际 Python 失败和修复、[用量面板](pycharm-usage.png)、跨项目隔离 |

数值取各运行记录中的 PASS 行，同一用例在多款 IDE 重复。见[实例、安装包和记录指纹](ide-results.json)。每个无界面实例各跳过一次需要图形本地历史的结构操作撤销，对应图形测试均通过。每款检查 320、400、480 像素和浅色、深色，包含计划、授权、失败状态、问答、审阅。截图抽查实际渲染及窄屏，中文输入法只模拟组合输入事件。重复打开和释放侧栏 12 次，检查任务回收和弱引用，未覆盖整日使用。

- 合成注册任务检索、确认计划、审阅授权、用副本观察测试失败、纠正、重新验证、拒绝、停止、手工选择、当前工程保存和外部修改失效。检查零测试、仅编译、超时、旧报告、策略变化、受限命令、已拒绝代码及路径。临时副本与本机执行权限的边界见[说明](../../docs/verification-1.0.md)。
- 测试中发现 SDK 262 会把紧邻段落的 Markdown 表格吞进正文。修复后重跑三款，核对两表偏移、代码块、拖选、粘贴和发送。另修复了规则测试依赖 IDE 文件缓存的前提，显式持有模拟当前文档。未放宽插件的已加载文档限定。早期失败记录不计入最终通过。
- 同一 34 轮合成历史、4,096 上下文上限、3 次组织输入，两个版本各请求 1 次模拟摘要。旧版漏掉此前“禁止修改支付逻辑”的指令，新版保留。估算总输入 2,340 → 2,451，重复行字节 4,576 → 4,748。共同的 7 个工具请求中，无歧义格式处理 1/4 → 4/4，3 个歧义或非法输入均拒绝。这不能证明真实费用下降。可用 `CODETWILL_TEST_ZIP=<包路径> bash scripts/context-probe.sh` 逐包复现。

## 复现

在项目根目录用 Bash 运行。设置 `AS_HOME`、`IDEA_HOME`、`PYCHARM_HOME` 为相应 SDK 根目录。为避免外部访问，使用本机已有 Gradle 分发及依赖，图形测试需可用的桌面。

```bash
source scripts/sdk.sh
export JAVA_HOME AS_HOME IDEA_HOME PYCHARM_HOME KOTLINC
./gradlew --offline offlineChecks buildPlugin verifyPluginStructure verifyPlugin
bash scripts/test.sh
export CODETWILL_TEST_ZIP="$PWD/build/distributions/assistant-1.0.0.zip"
bash scripts/smoke.sh "$AS_HOME" "$IDEA_HOME" "$PYCHARM_HOME"
UI_SMOKE=1 GRADLE_SMOKE=1 bash scripts/smoke.sh "$AS_HOME" "$IDEA_HOME" "$PYCHARM_HOME"
PERF_SMOKE=1 bash scripts/smoke.sh "$AS_HOME" "$IDEA_HOME" "$PYCHARM_HOME"
python3 -B -m unittest discover -s tests/eval
```

运行后从 `Testing` 行取各次实例目录，检查 `result.txt` 完整末行 OK，性能原始时序保存在同目录 CSV。IDE 自身可能尝试更新或加载欢迎页。测试用插件服务只连接本机回环地址。

## 同机性能

[原始测量](performance.json)由 `tests/perf/compare.py` 复核两个 ZIP 内的 JAR 和 6 组运行结果。单位为毫秒，表中为 P95，按 0.6.0 → 1.0.0 展示。每款 IDE 每个版本先预热 5 次，再输入 100 次，复用 30 次。模拟 10,460 字符、161 次增量渲染，向上滚动后停止跟随，再回到底部。两版独立运行，机器负载、索引和 JVM 预热仍会带来偏差。

| IDE | 输入到准备完成 | 输入总耗时 | 相同输入复用 | 回复渲染 | 界面事件等待 |
|---|---:|---:|---:|---:|---:|
| Android Studio | 281 → 262 | 291.140 → 268.713 | 17.839 → 1.703 | 17.877 → 12.620 | 11.428 → 5.237 |
| IntelliJ IDEA | 261 → 261 | 264.821 → 265.069 | 15.945 → 1.654 | 9.848 → 8.391 | 5.294 → 3.564 |
| PyCharm | 265 → 260 | 267.638 → 263.946 | 14.408 → 2.994 | 14.327 → 9.079 | 8.196 → 3.910 |

候选包每款 30 次复用均未多发 HTTP 请求。连续输入每组只发最后 1 次，无过期建议输出，滚动暂停和恢复均通过。渲染和事件等待的最大样本为 44.306 毫秒。IDEA 总耗时 P95 微升 0.248 毫秒，准备耗时持平。历史开发构建曾在 Android Studio 第 82 个输入缺失建议，原因未能确认。调整准备与防抖的重叠后，开发构建及最终验证中均未复现。时间统计不能证明在其他系统或真实模型服务下不会卡顿。

## 四组对照的离线演练

两份 SDK 包在同一个隔离 PyCharm 中分别走固定选模和实际的自动路由入口。[离线记录](rehearsal.json)绑定了构建、清单与 12 份输出的 SHA-256。64 项回归各一次，72 项独立任务各三次，四组共 1,120 次脚本作答。复算的 280 行逐题配对、1,700 次模拟请求、588 个实际送入模型上下文的引用位置与预期一致。脚本按预定答案作答。真实质量与节费字段留空。

- 评测程序通过 68 项 Python 检查，无跳过。分别校验正确解和错误解。对缺记录、替换产物等 17 项异常输入的核对都拒绝了无效证据。
- 独立注入的余额不足场景在发出第一条请求之前停止。账单缺失和流式响应中断各在第一条模拟调用后停止。以上均使用回环服务，未消耗真实模型额度。
- [评测规程和费用预估](campaign.md)单列付费前的准备和停止条件。离线演练不能证明实际模型的答题质量、提案的真实延迟或账号费用。
