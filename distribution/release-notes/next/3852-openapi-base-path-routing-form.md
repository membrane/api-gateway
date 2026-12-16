---
type: fix
area: OpenAPI
---
- An `api` with an OpenAPI document whose server URL (or `rewrite.basePath`) contains duplicate slashes or path parameters, e.g. `https://api.example.com/eu/ws//v1`, now receives requests. Since 7.7.1 no request matched such a base path. The base path is now compared like the request path, so `/eu/ws//v1/items` and `/eu/ws/v1/items` both match. The request is forwarded unchanged. [#3852](https://github.com/membrane/api-gateway/issues/3852)
