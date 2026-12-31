---
type: fix
area: OpenAPI
---
- An `api` without a `target` whose OpenAPI has HTTPS servers on different hosts now sends the host it connects to as server name (SNI) in the TLS handshake. Before, it always sent the host of the last server, so the backend could answer with the wrong certificate or refuse the connection. If the flow of such an API sets its own `destination`, the host of that destination is sent, or no server name if it is an IP address. The same applies if the OpenAPI has only HTTP servers, e.g. `http://localhost:8080`: their host is no longer sent as server name to an HTTPS `destination`. A `serverName` configured in the `ssl` of the `target` is no longer overwritten, so use it if the backend needs another name.
