---
type: fix
area: Plugins
---
- `jsonProtection`, `xmlProtection`: with `otherContentTypes: SKIP`, a multipart part whose Content-Type does not parse, e.g. `image/png,application/json`, is inspected instead of skipped.
- `xmlProtection`: a request whose Content-Type does not parse, or names a charset Java does not support, is answered with `400` instead of `500`.
- A Content-Type whose parameters do not parse, e.g. `application/soap+xml; action=http://x/y` with an unquoted `action`, is recognized by its type and subtype when a plugin checks whether content is JSON, XML, text or binary. Multipart types still need parameters that parse. `jsonProtection` and `xmlProtection` still answer a whole body with such a Content-Type with `400`.
