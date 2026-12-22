---
type: fix
area: Plugins
---
- `cors`: `Origin` is added to the `Vary` field of the response instead of replacing the backend's `Vary` values. Every response that passes through `cors` gets it, also responses to requests without `Origin` or from an origin that is not allowed.
- `cors`: Error responses of aborted flows after `cors`, e.g. a `502` when the backend is unreachable or a `500` when a plugin fails, now carry the CORS headers as well, so that the browser can read them instead of reporting a CORS error.
