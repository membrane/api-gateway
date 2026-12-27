---
type: fix
area: Plugins
---
- `jwtSign`: a request body that is not a JSON object, e.g. an array, an empty body or invalid JSON, is answered with `400` and a message that a JSON object is expected. Before, the answer was a `500` without the reason. For a response body it is still a `500`. A body that cannot be read or decoded, e.g. because of a broken `Content-Encoding`, is answered with `400` for requests and `502` for responses. [#4024](https://github.com/membrane/api-gateway/issues/4024)
- `jwtSign`: `jsonLimits` applies to the body to be signed. [#4024](https://github.com/membrane/api-gateway/issues/4024)
- `jwtSign`: decimals are signed with their precision and trailing zeros. Before, `0.1234567890123456789` was rounded and `2.50` became `2.5`. [#4024](https://github.com/membrane/api-gateway/issues/4024)
