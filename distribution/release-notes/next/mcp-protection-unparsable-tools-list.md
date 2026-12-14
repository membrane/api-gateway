---
type: fix
area: Plugins
---
- `mcpProtection` answers a JSON `tools/list` response that it cannot parse, e.g. because it exceeds the JSON limits, with 502 and a JSON-RPC error. Before, it forwarded the response unchanged.
