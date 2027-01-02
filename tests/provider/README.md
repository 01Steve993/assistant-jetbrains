# 模型服务离线验证

在仓库根目录使用项目已有的 SDK 和 Python 3，依次运行

```sh
scripts/test.sh
bash tests/provider/loopback.sh
```

第一条包含 [DeepSeek 工具回放](../offline/DeepSeekTools.kt)。第二条用临时编译的 `Model.kt` 将三个服务的地址改到同一台 `127.0.0.1` 服务器，只在测试 JVM 生效。发请求前会核对三个地址，使用固定假密钥。五组检查覆盖 OpenRouter 单密钥与独立档位、目录权限与失效、发出请求前的异常和取消及限流、OpenAI 两类接口、DeepSeek 原生行内补全。无需安装插件或设置 API Key。

## DeepSeek 工具调用对照

**保留 JSON 默认协议。** 同一组 20 个合成检索批次分别编码两次。只有参数符合本地约束才接受整批，整个测试不执行工具。

| 请求格式 | 合法批次还原正确 | 非法批次整批拒绝 |
| --- | ---: | ---: |
| 现有 JSON | 5/5 | 15/15 |
| 原生 `tool_calls` 测试实现 | 5/5 | 15/15 |

JSON 路径调用 `Client.read` 和 `actionObject`。原生路径按 [DeepSeek 流式协议](https://api-docs.deepseek.com/zh-cn/api/create-chat-completion/) 先按索引拼接，单次调用的参数最多 4096 个 UTF-16 单元，每批最多 5 个调用。两边都调用 `ToolCall.fromModel`，覆盖别名、重复字段、参数冲突、越界、非法路径、未知工具和混合批次。两边最终仍需返回合法编辑 JSON，公共的 `Edits.parse` 检查接受 1 个有效提案，拒绝 4 个格式、文件或锚点错误的提案。

原生回放依照[工具调用](https://api-docs.deepseek.com/zh-cn/guides/tool_calls/)与[思考模式](https://api-docs.deepseek.com/zh-cn/guides/thinking_mode/)文档，验证 Flash 和 V4 Pro 的关闭、低、高、最大四档。每组保留连续两轮的调用参数，按 ID 匹配乱序结果，拒绝缺失、重复及未知 ID。思考字段仅用合成标记检查回传，不写入指标。测试使用普通函数声明，未启用 Beta 严格模式。

当前插件收到纯 `tool_calls` 且没有正文时，会报告 `EMPTY_RESPONSE` 并保留用量。含正文的两种回放都能识别合成回执中的 80 个输入、64 个[缓存命中](https://api-docs.deepseek.com/zh-cn/guides/kv_cache/)和 8 个输出。缺少用量时预算以 `cost_unknown` 停止。回执和单价均为固定测试值。

### 样例来源与限制

既有 DeepSeek 直连评测的三个主配置共 648 条，33 条失败。按 `attempts.csv` 中 `provider=deepseek`、`pass=0` 筛选，每条记录对 `issues` 去重，10 条含 `EDIT_FORMAT`，5 条含 `TOOL_ARGUMENTS`，3 条含 `PROPOSAL_REJECTED`，分类可重叠。另有 3 条 `control-*` 分支失败均含工具参数错误，单独统计。

合成样例只模拟上述故障类别，未复用原始请求或推理文本。测试不覆盖真实模型生成、文件可访问性、检索相关性或端到端任务成功率。两个解码器共用参数校验规则，解析结果一致无法证明线上成功率、延迟或费用变化。
