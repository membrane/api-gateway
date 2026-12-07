---
type: breaking
area: Plugins
---
- `jsonProtection`, `xmlProtection`, `sqlInjectionProtection`: a Content-Type that repeats a parameter with different values, e.g. `application/xml; charset=utf-8; charset=iso-8859-1` or `multipart/form-data; boundary=a; boundary=b`, counts as ambiguous and is handled like other ambiguous Content-Types: `jsonProtection` and `xmlProtection` answer with `400`, `sqlInjectionProtection` with `onDetect: block` with `400`, or `502` for a response; with `onDetect: warn` it is only logged and passes. Before, the last value decided. A repeat with the same value, e.g. `charset=utf-8; charset="UTF-8"`, is still accepted. Clients that send conflicting values have to send one.
- Plugins that check whether content is JSON, XML, text or binary no longer recognize the type of such a Content-Type.
