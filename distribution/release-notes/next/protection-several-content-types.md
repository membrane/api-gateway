---
type: breaking
area: Plugins
---
- `jsonProtection`, `xmlProtection`: a body or multipart part with an ambiguous Content-Type is rejected with `400`, whatever `otherContentTypes` says. Ambiguous means several Content-Type header fields, even identical ones, or one whose type does not parse, e.g. `image/png,application/json`. Before, the first field decided, and with `otherContentTypes: SKIP` a multipart part with such a Content-Type was skipped.
- `sqlInjectionProtection`: a body with an ambiguous Content-Type is rejected with `400`, or `502` for a response, instead of being scanned by the first field. With `onDetect: warn` it is only logged and passes.
