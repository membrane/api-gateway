---
type: fix
area: HTTP Transport and Runtime
---
- A backend's `426 Upgrade Required` reaches the client with its `Upgrade` field again (RFC 9110 §15.5.22), listing only the protocols the API accepts for an upgrade: `websocket` with a `webSocket` plugin, `tcp` when TCP upgrades are allowed. Since 7.10.0 the field was removed.
