---
type: fix
area: Plugins
---
- `mcpProtection`: Denied tools are now also removed from `tools/list` responses the MCP server sends as `text/event-stream`. An event-stream `tools/list` response that cannot be parsed is answered with `502` and a JSON-RPC error [#3881](https://github.com/membrane/api-gateway/issues/3881)
