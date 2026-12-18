---
type: fix
area: Plugins
---
- `sqlInjectionProtection` reads a JSON body from its bytes, as JSON parsers do: the encoding (UTF-8, UTF-16 or UTF-32) is detected from the content, since JSON defines no `charset` parameter (RFC 8259, section 11). Only a body that does not parse that way is decoded with the declared charset and then parsed. Before, the body was always decoded with the declared charset, or as UTF-8 without one.
