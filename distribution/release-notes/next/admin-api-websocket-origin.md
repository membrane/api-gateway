---
type: fix
area: Admin Console
---
- `adminApi`: the WebSocket endpoint `/ws` answers `403` to a connection opened by a page of another origin, like the admin console does for requests that change state. Serve a frontend from the same origin as the admin API. A reverse proxy in front has to keep `Host` or set `X-Forwarded-Host`, and set `X-Forwarded-Proto` if it terminates TLS.
