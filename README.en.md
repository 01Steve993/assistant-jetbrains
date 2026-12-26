# CodeTwill

A free, open-source coding assistant for JetBrains IDEs. CodeTwill runs inside your IDE and connects directly to DeepSeek, OpenAI, an OpenAI-compatible service or Ollama. Its user interface is in Simplified Chinese.

[中文说明](README.md) · [Download 0.3.6](https://github.com/01Steve993/assistant-jetbrains/releases/download/v0.3.6/codetwill-0.3.6.zip) · [Privacy policy](docs/privacy.md) · [MIT license](LICENSE)

## Getting started

1. In **Settings → Plugins**, open the gear menu, choose **Install Plugin from Disk**, select the signed ZIP and restart if prompted. For GitHub updates, add the [repository feed](https://github.com/01Steve993/assistant-jetbrains/releases/latest/download/updatePlugins.xml) to **Manage Plugin Repositories**.
2. Open **CodeTwill**. Select a provider and enter your key, or select your running Ollama instance. Model discovery contacts the specified address. Pick separate models for chat and inline suggestions.
3. Read the data notice and choose **同意并启用 CodeTwill** to opt in. Upgrading from Assistant preserves your keys and history. Open **Settings → Tools → CodeTwill** and explicitly enable sending project context to resume. You can revoke consent there at any time.
4. For sensitive projects, add an empty `.noai` file to the project root before enabling access. Use **CodeTwill · 项目隐私** to restrict individual projects or add exclusions.

## Working with code

- **问答 (Ask)** searches allowed project files and provides source references. The active file follows your editor automatically. Use `@` for other files or symbols.
- **编辑 (Edit)** proposes cross-file changes. Inspect the native diff, apply individual hunks or whole files, and confirm deletions separately. Verify changes with your own tests.
- **Inline completion** supports Java, Kotlin and Python. Use a model that supports prefix/suffix completion. Some chat models cannot do this. Press Tab to accept a suggestion.

![Project chat in an isolated PyCharm sample](docs/screenshots/project-chat.png)

![Reviewing two proposed file changes](docs/screenshots/review-dark.png)

Screenshots show a synthetic project and simulated model replies in native PyCharm components. The plugin is free. Providers may charge for inference and apply their own data policies. CodeTwill has no telemetry or developer-operated model relay.

## Compatibility and support

Targets IntelliJ Platform 262–263. See the [verification report](docs/verification.md) for tested IDE builds and limitations. The plugin ID remains `dev.luke.assistant`. Report bugs via [GitHub Issues](https://github.com/01Steve993/assistant-jetbrains/issues) without credentials, private code or chat logs. For private support, email [01Steve993](mailto:manmail9930@gmail.com).
