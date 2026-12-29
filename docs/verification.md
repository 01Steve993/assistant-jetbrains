# CodeTwill 0.4.2 验证记录

2026-12-28 至 2026-12-29 · macOS Apple Silicon · [上一版验证记录](verification-0.3.6.md)

## 安装包

[签名 ZIP](https://github.com/01Steve993/assistant-jetbrains/releases/download/v0.4.2/codetwill-0.4.2.zip) 已通过 JetBrains Marketplace ZIP Signer 0.1.45 和维护者[公钥证书](../scripts/marketplace.crt)验签。包内仅含插件 JAR，插件 ID 为 `dev.luke.assistant`。下列两项哈希分别用于核对下载文件和实际测试的插件。

| 文件 | SHA-256 |
| --- | --- |
| `codetwill-0.4.2.zip` | `887b4ecce8b36974b6affee6e89d2f14283bec4056e0c61c359f8f51b591714f` |
| `Assistant/lib/assistant.jar` | `818f901081bbb43762973b5786a0823fcd1cd3fa78111831af9629ea852f0c25` |

## 兼容性与回归

| IDE | Plugin Verifier | 功能测试 |
| --- | --- | --- |
| PyCharm PY-263.9005.85 | Compatible，2 项实验性 API 使用，1 项弃用调用 | 图形环境 83 项通过，无窗口环境 52 项通过 |
| IntelliJ IDEA IU-263.9005.84 | Compatible，2 项实验性 API 使用，1 项弃用调用 | 无窗口环境 Java 专项 16 项通过，通用回归 52 项通过 |
| Android Studio AI-262.10968.63.2623.17261753 | Compatible，2 项实验性 API 使用 | 本次仅检查二进制兼容性 |

功能测试使用独立 IDE 配置、合成工程和本机模拟服务。IDEA 的 Java 专项核对了行内补全、跨模块声明与引用查找，以及同时修改和创建 Java 文件。通用回归用例依赖 Python 样例，在 IDEA 测试配置中将 `.py` 作为纯文本处理。无窗口环境跳过依赖图形界面本地历史的结构操作撤销。

`scripts/test.sh` 通过 322 项离线检查。36 道工程任务正常回放全部通过，每题模拟一次可纠正的回复错误时全部通过，持续返回错误时均未通过。缺少计费数据时，预算检查按预期停止。以上为脚本化回放。真实模型的历史基准、适用版本和判分限制见[评测说明](evaluation.md)。
