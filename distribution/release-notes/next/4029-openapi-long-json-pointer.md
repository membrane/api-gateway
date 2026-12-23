---
type: fix
area: OpenAPI
---
- OpenAPI validation of the formats `json-pointer`, `relative-json-pointer` and `bcp47`: long values, e.g. a JSON pointer of 5,000 characters, are validated. Before, they were answered with a `500`.
