---
type: breaking
area: Plugins
---
- `transform`, `analyser` and the XML Schema and Schematron validation of `validator` answer a message whose body cannot be decoded with its `Content-Encoding`, or is shorter than its `Content-Length`, like other plugins: `400` with the problem type `https://membrane-api.io/problems/user/body-decoding` for a request that cannot be decoded, and `502` with the type `https://membrane-api.io/problems/gateway` for a backend response. Before, `transform` and `validator` reported a transformation or validation error, for a backend response with `500`, or with `400` in the case of Schematron, and `analyser` passed the message on. `analyser` reads only as far as the elements it extracts, so it still passes on a message whose body fails behind them. Clients, dashboards and alerts that match on the status or the type have to be updated. [#4069](https://github.com/membrane/api-gateway/issues/4069)
