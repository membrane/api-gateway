---
type: fix
area: OpenAPI
---
- An `api` without a `target` whose OpenAPI has no `servers` or only relative server URLs, e.g. `/v1`, no longer answers every request with `500`. The flow can answer the request, e.g. with `return`, or choose the backend with `destination`. If an OpenAPI has relative and absolute server URLs, requests are forwarded to the absolute ones. The request path is forwarded unchanged, so the paths of these server URLs have to be the same. [#4084](https://github.com/membrane/api-gateway/issues/4084)
