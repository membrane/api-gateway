---
type: fix
area: HTTP Transport and Runtime
---
- A backend response whose body cannot be read or decoded, e.g. a broken `Content-Encoding` or chunked framing, or a connection closed in the middle of the body, is answered with `502 Bad Gateway` instead of `500` (RFC 9110 §15.6.3). A body over the `limit` is already answered with `502`.
- `json2Xml` answers a backend response that is not valid JSON, including an empty body, with `502 Bad Gateway` instead of `500`. A response that parses but does not match the XML Schema is still answered with `500`, and so is malformed XML or SOAP from the backend, in `xml2Json`, `soap2Json` and OpenAPI validation alike.
- A backend response whose body cannot be read, invalid JSON in `json2Xml`, and a backend connection that is reset or closed before the response is complete are reported with the problem type `https://membrane-api.io/problems/gateway`, like a backend that cannot be reached. Before, their type was `https://membrane-api.io/problems/internal`. Clients, dashboards and alerts that match on the type have to be updated.
- OpenAPI response validation answers an item of a sequential body, such as `application/jsonl`, that cannot be parsed, and a `multipart/form-data` response without a `boundary`, with `502 Bad Gateway` instead of `500`. A JSON response body that cannot be parsed decides the status even if the response has other validation errors, e.g. a missing header. [#3739](https://github.com/membrane/api-gateway/issues/3739)
