---
type: fix
area: OpenAPI
---
- An `api` without a `target` whose OpenAPI has HTTPS servers on different hosts now sends the host it connects to as server name (SNI) in the TLS handshake. Before, it always sent the host of the last server, so the backend could answer with the wrong certificate or refuse the connection. A `serverName` configured in the `ssl` of the `target` is no longer overwritten.
