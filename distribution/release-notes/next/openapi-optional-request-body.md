---
type: fix
area: OpenAPI
---
- OpenAPI validation: a request without a body is accepted when the operation's request body is optional, which is the OpenAPI default. When the body is declared `required: true`, the request is answered with `400` "Request requires a body, but has none.". Before, an empty JSON request body was answered with `500`, and a request without a body or Content-Type got `400` "Request has a body, but no Content-Type header.".
