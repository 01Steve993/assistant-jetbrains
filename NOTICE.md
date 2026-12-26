# CodeTwill 来源与许可

本项目原名 Assistant，由社区独立开发，未与 DeepSeek、JetBrains 或阿里云关联。项目源码采用 MIT 许可，见 LICENSE。模型服务和 IDE 各自适用其服务条款及许可。

- Gradle Wrapper 脚本与 JAR 来自 [Gradle v9.3.1](https://github.com/gradle/gradle/tree/v9.3.1)，适用 [Apache License 2.0](https://github.com/gradle/gradle/blob/v9.3.1/LICENSE)。它们只参与构建。
- Kotlin、协程、Gson 和 IntelliJ Platform API 由目标 IDE 提供，本地脚本构建的插件不附带 IDE 运行时。
- 接口依据 [DeepSeek 模型表](https://api-docs.deepseek.com/zh-cn/quick_start/pricing/)、[FIM 补全](https://api-docs.deepseek.com/zh-cn/api/create-completion/)、[Ollama API](https://docs.ollama.com/api/introduction) 和 IntelliJ Platform SDK 实现。
- [Continue](https://github.com/continuedev/continue) 和 [Tabby](https://github.com/TabbyML/tabby) 用于功能调研。插件未引入这两个项目的源文件、图标或服务。

- 分发签名使用 [JetBrains Marketplace ZIP Signer](https://github.com/JetBrains/marketplace-zip-signer)，兼容性检查使用 [IntelliJ Plugin Verifier](https://github.com/JetBrains/intellij-plugin-verifier)。这两项工具不随插件分发。
