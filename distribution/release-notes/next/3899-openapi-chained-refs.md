---
type: fix
area: OpenAPI
---
- OpenAPI validation follows chained `$ref`s, e.g. a request body in `components/requestBodies` that is itself a `$ref` to another one. Before, only the first reference was resolved, so `required: true`, the body schema, response headers and the response body schema behind a chained reference were not checked. This applies to request bodies, responses and response headers.
- A circular `$ref` to a request body, response or header now fails validation with `500` "Could not parse OpenAPI … Check syntax and references.", as an unresolvable one does. Before, a circular reference was ignored and the message passed unchecked.
