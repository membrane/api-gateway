---
type: fix
area: Plugins
---
- `adminApi`: `/api/<id>` also finds an API whose id or name starts with `health`, `apis`, `calls` or `ws`, e.g. `/api/health-check` or `/api/wsdl-orders`. Before, the health, API list, calls or WebSocket endpoint answered. These endpoints now only answer at their own path, e.g. `/health` or `/health/`, but no longer at `/healthz` or `/health/x`.
