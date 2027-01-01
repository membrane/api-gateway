---
type: fix
area: HTTP Transport and Runtime
---
- If the `target` has `ssl` and the flow chooses a backend with an `http://` URL, e.g. with `destination`, the backend is called without TLS. Before, the request failed with an internal error.
