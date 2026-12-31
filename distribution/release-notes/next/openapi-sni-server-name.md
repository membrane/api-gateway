---
type: fix
area: OpenAPI
---
- An `api` without a `target` that forwards to the HTTPS servers of its OpenAPI now sends the host it connects to as server name (SNI) in the TLS handshake. Before, with several servers on different hosts, it always sent the host of the last one, and with `destination` in the flow the host from the OpenAPI, so the backend could answer with the wrong certificate or refuse the connection. A `serverName` configured in the `ssl` of the `target` is no longer overwritten.
