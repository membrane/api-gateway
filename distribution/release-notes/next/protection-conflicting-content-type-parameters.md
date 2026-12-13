---
type: breaking
area: Plugins
---
- `jsonProtection`, `xmlProtection`, `sqlInjectionProtection`: a Content-Type that repeats a parameter with different values, e.g. `application/xml; charset=utf-8; charset=iso-8859-1` or `multipart/form-data; boundary=a; boundary=b`, counts as ambiguous and is handled like other ambiguous Content-Types: `jsonProtection` and `xmlProtection` answer with `400`, `sqlInjectionProtection` with `onDetect: block` with `400`, or `502` for a response; with `onDetect: warn` it is only logged and passes. Before, the last value decided. A repeat with the same value, e.g. `charset=utf-8; charset="UTF-8"`, is still accepted. Clients that send conflicting values have to send one.
- Plugins that check whether content is JSON, XML, text or binary no longer recognize the type of such a Content-Type.
- `jsonProtection`, `xmlProtection`, `sqlInjectionProtection`: a Content-Type whose `boundary`, `charset`, `start` or `type` parameter uses the RFC 2231 form for encoded or continued values, e.g. `boundary*=''b` or `charset*0=iso-8859; charset*1=-1`, counts as ambiguous, too, and is handled the same way. These parameters never need that form; clients have to send the plain one, e.g. `boundary=b`.
