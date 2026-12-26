---
type: breaking
area: Plugins
---
- `ntlm`: with `retries: 0`, a request with a body is answered with `502` if the backend asks for NTLM, as Membrane keeps no copy of the body to repeat the request. Before, a `GET` was sent instead. Set `retries` to 1 or more. [#4036](https://github.com/membrane/api-gateway/issues/4036)
