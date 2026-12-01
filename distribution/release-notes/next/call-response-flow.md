---
type: breaking
area: Plugins
---
- `call` in the response flow works on the response: the URL is evaluated against the response, the response's header fields are sent, and `POST`, `PUT` and `PATCH` send the response body. The endpoint's body replaces the response body, and its header fields replace the response's fields of the same name. The status code of the response is kept. Before, `call` in the response flow worked on the request and left the response unchanged.
- A `call` directly under `flow` runs in both flows, as before: it calls the endpoint before the target and again after it. The call after the target now sends the target's response and changes it as described above. Before, it sent the request and left the response unchanged. To keep the target's response as it is, put the `call` under `request`.
