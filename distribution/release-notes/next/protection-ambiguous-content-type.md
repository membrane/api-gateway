---
type: fix
area: Plugins
---
- `jsonProtection`, `xmlProtection`: with `otherContentTypes: SKIP`, a body or multipart part with several Content-Type lines, or with one that does not parse, is inspected instead of skipped.
- `sqlInjectionProtection`: a body with several Content-Type lines, or with one that does not parse, is scanned as JSON, as form data and as text.
- `xmlProtection`: a request whose Content-Type does not parse is answered with `400` instead of `500`, as `jsonProtection` does.
