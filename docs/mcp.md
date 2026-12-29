# 只读 MCP 服务

CodeTwill 可以把当前项目的六个检索工具提供给本机其他 Agent。它使用 [MCP Streamable HTTP](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports)，每次调用返回一份 JSON。默认关闭，无需安装后台服务。

握手中的 `codetwill-project-search` 和 `1.0.0` 标识检索服务及其实现版本，插件版本和 MCP 协议版本独立维护。

## 连接

1. 在受信任的本地项目中，确认已在 CodeTwill 设置中授权发送代码，且项目隐私设置允许访问。
2. 打开侧栏右上角的更多菜单，选择「只读 MCP 服务…」。确认后会显示本机地址和临时令牌。
3. 在受信任的客户端中选择 Streamable HTTP，填写完整地址，认证使用 Bearer Token。若客户端只提供请求头配置，将 `Authorization` 设为 `Bearer <临时令牌>`。只在客户端的安全凭据设置中保存令牌，避免写入项目文件、命令行历史或聊天消息。
4. 选择「保持运行」。用客户端列举工具，再尝试查找一个项目内的公开符号。结束后从同一菜单选择「停止服务」。

服务仅监听 `127.0.0.1` 的随机端口，路径为 `/mcp`。关闭项目也会停止监听。再次开启会生成新的令牌和地址，客户端需要重新配置。临时令牌与模型 API Key、Marketplace 发布令牌相互独立。

## 数据边界

- 每个项目独立启停。持有临时令牌的客户端可以反复读取允许范围内的文件和代码片段，并可能自行发送到外部服务。请将项目内容和检索结果视作不受信任的数据。
- 仅允许本地项目内容根内、已保存的文本文件。遵循 `.noai`、`.aiignore`、`.gitignore`、内置敏感文件过滤和项目排除规则。不会向客户端提供聊天记录、编辑器选区、未保存的改动或 CodeTwill 的模型凭据。文件中的硬编码密钥仍可能被读到，请提前排除相应路径。
- 禁止操作文件、执行命令或调用模型。撤回发送授权、禁用项目或在根目录创建 `.noai` 会使访问被拒绝。要使令牌永久失效，请停止服务。
- 所有请求必须携带匹配的本机 Host 和有效的 Bearer 凭据。如携带 Origin，只接受与本机监听地址相同的来源。浏览器跨域请求无法使用该服务。

## 检索工具

| 名称 | 输入与输出 |
| --- | --- |
| `list_files` | 可选 `query` 用于筛选项目路径 |
| `search_files` | 按相对路径片段查找文件 |
| `search_code` | 以字面文本查找代码，返回路径、行号及片段 |
| `find_symbol` | 按标识符查找可能的声明 |
| `find_references` | 按标识符查找可能的引用 |
| `read_file` | `query` 为完整项目相对路径，可选 `start` 从 1 开始，`lines` 默认 100、最多 250 |

示例请求如下。请先完成客户端的初始化握手。

```json
{
  "jsonrpc": "2.0",
  "id": 2,
  "method": "tools/call",
  "params": {
    "name": "read_file",
    "arguments": { "query": "data/users.py", "start": 1, "lines": 10 }
  }
}
```

单次检索最多返回 12 条匹配。单次读取还受 2,400 个估算 token 的片段预算限制。符号和引用采用 IDE 索引及文本启发式匹配，索引未完成时可能遗漏结果。不能使用 `@current` 读取当前窗口，工具返回的文件编号仅在单次调用内有效。

## 协议与排查

按 [MCP 初始化流程](https://modelcontextprotocol.io/specification/2025-11-25/basic/lifecycle) 使用 `initialize`、`notifications/initialized`、`ping`、`tools/list`、`tools/call`。支持 2025-11-25、2025-06-18 和 2025-03-26，使用无状态 JSON 响应，不开放 SSE 消息流或 OAuth 登录。仅接受 UTF-8 单条 JSON-RPC POST，正文最大 16 KiB。同时最多处理 4 个请求，单次检索超时 15 秒。

- HTTP 401 时检查令牌是否已失效。HTTP 403 时检查项目权限、`.noai`、Host 和 Origin。
- GET 返回 HTTP 405 表示不提供 SSE 订阅。请使用 Streamable HTTP 客户端。
- HTTP 429 表示并发已满。若没有找到文件，先检查是否已保存、是否在项目内容根内及是否命中排除规则。
