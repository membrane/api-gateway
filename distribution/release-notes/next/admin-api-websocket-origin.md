---
type: fix
area: Admin Console
---
- `adminApi`: the WebSocket endpoint `/ws` answers `403` to a connection opened by a page of another origin, like the admin console does for requests that change state.
