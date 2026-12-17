---
type: fix
area: HTTP Transport and Runtime
---
- A backend response whose body cannot be read or decoded, e.g. a broken `Content-Encoding` or chunked framing, or a connection closed in the middle of the body, is answered with `502 Bad Gateway` instead of `500` (RFC 9110 §15.6.3). A body over the `limit` is already answered with `502`. A body that was received intact but cannot be parsed, e.g. malformed JSON, XML or SOAP, is still answered with `500`.
- An XPath or JSONPath expression, e.g. in `if`, `choose`, `setHeader` or a `${...}` template, that cannot parse a backend response body as XML or JSON is answered with `500` instead of `502`, like plugins that cannot parse it, e.g. `json2Xml`. A request body that does not parse still gets `400`.
- A backend response whose body cannot be read, and a backend connection that is reset or closed before the response is complete, are reported with the problem type `https://membrane-api.io/problems/gateway`, like a backend that cannot be reached. Before, their type was `https://membrane-api.io/problems/internal`. Clients, dashboards and alerts that match on the type have to be updated. [#3739](https://github.com/membrane/api-gateway/issues/3739)
