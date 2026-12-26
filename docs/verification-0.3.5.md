# Assistant 0.3.5 验证记录

2026-12-26 · macOS Apple Silicon · PyCharm 2026.3（PY-263.9005.85）

## HTTP 429

在本机模拟接口覆盖余额耗尽、通用额度不足、项目支出上限、密钥支出上限、速率限制与未知响应。检查具体错误码优先于通用额度类型、等待时间遵循 `Retry-After`、重复请求在冷却期内不发出、更换密钥后可以立即请求。模拟响应中故意放入的敏感文本没有出现在提示里。

隔离环境中的短请求确认服务可同时返回 `credit_balance_exhausted` 和 `insufficient_quota`。诊断未发送项目或聊天历史。新提示使用本机模拟响应验证，本轮未验证 GPT 成功生成。

## 回归与安装

| 检查 | 结果 |
| --- | --- |
| `scripts/test.sh` | 198 项离线断言通过 |
| `UI_SMOKE=1 scripts/smoke.sh` | 65 项图形检查通过 |
| `python3 scripts/smoke.py "$HOME/Applications/PyCharm.app/Contents"` | 41 项无窗口检查通过 |

PyCharm 安装目录中的 JAR 与图形测试、无窗口测试及安装包一致。保留 0.3.4 回退包。参见[使用说明](../README.md)和[上一版记录](verification-0.3.4.md)。
