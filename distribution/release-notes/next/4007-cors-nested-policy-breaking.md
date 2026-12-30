---
type: breaking
area: Plugins
---
- `cors`: If the origin of a request is not allowed, `Access-Control-Allow-Origin`, `Access-Control-Allow-Credentials` and `Access-Control-Expose-Headers` are now removed from the response, also when the backend or the `cors` of an internal API has set them. Before, they were passed on, so a stricter `origins` list on the public API had no effect. If browsers call your API from an origin that only the backend allows, add it to `origins`. This also applies to `Origin: null`, which browsers send e.g. for local files and sandboxed iframes: the default `*` does not include it, use `origins: "* null"` to allow it. [#4007](https://github.com/membrane/api-gateway/issues/4007)
- `cors`: Without `credentials: true`, `Access-Control-Allow-Credentials: true` from the backend is now removed from responses to requests with an `Origin` field. Before, it was replaced with `false` only if the request had a `Cookie` or `Authorization` field. If browsers send credentials to your API, set `credentials: true` and list the origins. [#4007](https://github.com/membrane/api-gateway/issues/4007)
