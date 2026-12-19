---
type: fix
area: Plugins
---
- `mcpProtection` and `jsonRPCProtection` read JSON bodies as JSON parsers do: the encoding (UTF-8, UTF-16 or UTF-32) is detected from the content, and a `charset` parameter in the Content-Type is ignored, since JSON defines none (RFC 8259, section 11). Before, the body was decoded with the declared charset, or as UTF-8 without one, so for example a UTF-16 request was rejected as invalid JSON. A body that is not valid text in the detected encoding is now rejected as invalid JSON.
