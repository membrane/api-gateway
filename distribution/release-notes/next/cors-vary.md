---
type: fix
area: Plugins
---
- `cors`: `Origin` is added to the `Vary` field of the response instead of replacing the backend's `Vary` values. Every response that passes through `cors` gets it, also responses to requests without `Origin` or from an origin that is not allowed.
