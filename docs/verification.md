# CodeTwill 0.3.6 验证记录

2026-12-26 · macOS Apple Silicon · Kotlin 2.4.0 · JDK 25

## 交付物

[签名 ZIP](https://github.com/01Steve993/assistant-jetbrains/releases/download/v0.3.6/codetwill-0.3.6.zip) 使用 JetBrains Marketplace ZIP Signer 0.1.45 和维护者[公钥证书](../scripts/marketplace.crt)验签。签名前后的 ZIP 内各项内容一致，版本、插件 ID、兼容范围与更新清单一致。检查了浅色和深色 40×40 SVG、许可文件及支持信息。插件包不含测试入口、样本或签名私钥。

SHA-256 `282049622eb52e22b16de70f7b98fafb646ab9c1f6ad53ec2dfb832dc5a7ae8f`

## 兼容性

使用 IntelliJ Plugin Verifier 1.411 对签名包进行离线二进制检查。

| 目标 | 检查结果 | 备注 |
| --- | --- | --- |
| Android Studio AI-262.10968.63.2623.17261753 | Compatible | 2 项实验性 API 使用 |
| IntelliJ IDEA IU-263.9005.84 | Compatible | 2 项实验性 API 使用，1 项弃用调用 |
| PyCharm PY-263.9005.85 | Compatible | 2 项实验性 API 使用，1 项弃用调用 |

三款 IDE 均无内部 API 使用报告。实验性项来自行内补全的手动触发事件 `ManualCall`，弃用项是打开原生审阅页的 `FileEditorManager.openFile`。保留 262 平台支持，升级基线时需复查。这些结果只覆盖列出的具体版本。Android Studio 和 IDEA 本轮未做交互回归。

## 功能回归

| 检查 | 结果 |
| --- | --- |
| `scripts/test.sh` | 201 项离线断言通过 |
| `UI_SMOKE=1 scripts/smoke.sh` | 隔离 PyCharm 图形环境 70 项通过 |
| `python3 scripts/smoke.py "$HOME/Applications/PyCharm.app/Contents"` | 隔离 PyCharm 无窗口环境 43 项通过 |

- 首次配置和旧配置默认不授权。设置页可显式启用、撤回，撤回后直接补全和项目问答均被拦截。保留原插件 ID、存储组件名、历史路径和凭证标识。
- 核对编辑器及项目树的 CodeTwill 右键菜单。检查 320、400、480 像素的首次使用面板、问答与编辑布局，覆盖深浅主题对话、Markdown 流式显示、滚动、模型切换和多文件审阅。输入法为模拟事件测试。
- 签名包在另一个隔离 PyCharm 中以合成工程和本地回环服务生成[项目问答](screenshots/project-chat.png)与[跨文件审阅](screenshots/review-dark.png)演示。未向真实模型发送业务代码。未验证真实服务生成质量或 Marketplace 审核结果。

[使用说明](../README.md) · [隐私政策](privacy.md) · [上一版本](verification-0.3.5.md)
