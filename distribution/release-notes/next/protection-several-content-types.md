---
type: breaking
area: Plugins
---
- `jsonProtection`, `xmlProtection`: a body or multipart part with several Content-Type header fields is rejected with `400`, whatever `otherContentTypes` says, even if the fields are identical. Before, the first field decided.
- `sqlInjectionProtection`: a body with several Content-Type header fields, or with one whose type does not parse, is rejected with `400`, or `502` for a response, instead of being scanned by the first field.
