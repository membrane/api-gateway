---
type: fix
area: OpenAPI
---
- OpenAPI validation accepts a request without a body when the operation declares a `requestBody` that is not `required: true`, as the OpenAPI specification says. A missing body that is `required: true` is answered with `400` "Request body is required.". Before, a request with `Content-Type: application/json` and no body failed with `500`, and a request without a body and without `Content-Type` was rejected with "Request has a body, but no Content-Type header". An empty request to an operation whose `requestBody` is not `required: true` now passes validation and reaches the backend: if the operation needs a body, declare `required: true`.
- OpenAPI validation accepts a response without a body when the response declares `content`. Before, a response with `Content-Type: application/json` and no body failed with `500`.
