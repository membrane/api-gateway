---
type: breaking
area: Plugins
---
- `cors`: If the origin of a request is not allowed, `Access-Control-Allow-Origin`, `Access-Control-Allow-Credentials` and `Access-Control-Expose-Headers` are now removed from the response, also when the backend or the `cors` of an internal API has set them. Before, they were passed on, so a stricter `origins` list on the public API had no effect. If browsers call your API from an origin that only the backend allows, add it to `origins`. [#4007](https://github.com/membrane/api-gateway/issues/4007)
