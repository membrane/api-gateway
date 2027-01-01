---
type: breaking
area: Plugins
---
- `ntlm`: with `retries: 0`, a request with a body is answered with `502` if the backend asks for NTLM, unless another plugin has read the body before: Membrane streams the body and keeps no copy to repeat the request. Before, a `GET` was sent instead. Set `retries` to 1 or more. [#4036](https://github.com/membrane/api-gateway/issues/4036)
- `ntlm`: Membrane logs in for each request separately, so each request needs the header fields with the credentials. Before, the backend connection was kept for the next request on the client connection. Further requests on the same client connection now also need three round trips to the backend, a new backend connection and a login that the backend may have to check with the domain controller. Test this first if you have a high load. [#4036](https://github.com/membrane/api-gateway/issues/4036)
