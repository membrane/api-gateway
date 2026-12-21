---
type: improvement
area: Plugins
---
- `membraneMCPServer`: the exchange tools hide the same header fields as `log`, e.g. `X-Api-Key` and `X-Auth-Token` in addition to `Authorization` and `Cookie`. Query parameters like `access_token` or `api_key` in the request path are masked.
