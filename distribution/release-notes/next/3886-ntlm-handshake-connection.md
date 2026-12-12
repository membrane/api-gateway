---
type: fix
area: Plugins
---
- `ntlm`: the handshake runs on a backend connection of its own and with the target's TLS settings. Before, it reused the connection of the challenge after that connection had been returned to the connection pool, and it failed with `500` when a plugin had read the body of the challenge first.
- `ntlm`: a `HEAD` request is authenticated with `HEAD` requests. Before, they were sent as `GET`, and the body of the response stayed unread on the backend connection kept for the client.
