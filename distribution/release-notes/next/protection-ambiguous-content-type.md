---
type: fix
area: Plugins
---
- `jsonProtection`, `xmlProtection`: with `otherContentTypes: SKIP`, a body or multipart part with several Content-Type lines, or with one that does not parse, is inspected instead of skipped.
- `sqlInjectionProtection`: a body with several Content-Type lines, or with one that does not parse, is scanned as JSON, as form data and as text.
- `xmlProtection`: a request whose Content-Type does not parse, or names a charset Java does not support, is answered with `400` instead of `500`.
- A Content-Type whose parameters do not parse, e.g. `application/soap+xml; action=http://x/y` with an unquoted `action`, is recognized by its type and subtype when a plugin checks whether content is JSON, XML, text or binary. Multipart types still need parameters that parse.
