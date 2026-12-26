# Assistant 0.3.4 验证记录

2026-12-26 · macOS Apple Silicon · PyCharm 2026.3（PY-263.9005.85）

## 侧栏

- 会话标题沿用 IDE 粗体字，默认字号从 13 调至 16。模式栏和标题间距从 5 增至 12 个逻辑像素。用「逐行解释 profile.py 的用户资料加载流程」测试，最窄的 320 像素侧栏也能完整显示。更长的标题仍可悬停查看全文。
- 思考深度下拉框从 96 缩至 72 个逻辑像素，释放的空间留给模型名称。分别检查了所有档位在选中区域和菜单项中的文字，保留「思考深度」无障碍名称和提示。
- 在隔离工程中用模拟接口验证问答和编辑审阅，覆盖 Islands Light 和 Islands Dark 的 320、400、480 像素侧栏。检查标题字号、间距、选择器对齐、发送按钮位置及流式阅读。截图和结果保存在本机 `build/reports/0.3.4/`。

## 测试与升级

| 检查 | 结果 |
| --- | --- |
| `scripts/test.sh` | 184 项离线断言通过 |
| `UI_SMOKE=1 scripts/smoke.sh` | 65 项图形检查通过 |
| `python3 scripts/smoke.py "$HOME/Applications/PyCharm.app/Contents"` | 41 项无窗口检查通过 |

日常 PyCharm 于 15:16:13 加载 `Assistant (dev.luke.assistant, 0.3.4)`。在原会话中确认标题与模式栏的间距增大，所选项显示「关」，DeepSeek 可选「关、低、高、最大」。本次没有发起真实模型生成请求。升级前后核对的会话历史和配置文件哈希相同。其他 IDE 未安装。

安装目录、图形和无窗口测试使用的插件 JAR 与分发包一致。保留 0.3.3 回退包，未设置自动更新源。参见[使用与回退说明](../README.md)及[上一版记录](verification-0.3.3.md)。

| 文件 | SHA-256 |
| --- | --- |
| `assistant-0.3.4.zip` | `b013538e7c07777c906040ef307e02653ed98a3ee1245e7f04c402b229c92852` |
| `Assistant/lib/assistant.jar` | `546765f6bbc58897986d5c34472b1e42b8eb63a64e4630f5d89452418b678c90` |
| `assistant-0.3.3.zip` | `2d8f3e6eea25945b69a0f14b80301a1ffbe983169eb4309192a390fac3644559` |
