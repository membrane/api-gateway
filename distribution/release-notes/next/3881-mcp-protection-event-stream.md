---
type: fix
area: Plugins
---
- `mcpProtection`: Denied tools are now also removed from `tools/list` responses the MCP server sends as `text/event-stream`. A `tools/list` response that cannot be parsed, or whose `Content-Encoding` Membrane does not decode, is answered with `502` and a JSON-RPC error [#3881](https://github.com/membrane/api-gateway/issues/3881)
