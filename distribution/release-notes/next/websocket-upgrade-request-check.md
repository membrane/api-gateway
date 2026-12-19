---
type: fix
area: Plugins
---
- `webSocket` only treats a `GET` with `Connection: Upgrade` and `Upgrade: websocket` as a WebSocket handshake (RFC 6455 §4.1). Other requests with `Upgrade: websocket` are no longer sent to the plugin's `url`; with `Connection: Upgrade` they are answered with `403`, like an upgrade without the plugin.
