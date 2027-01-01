---
type: breaking
area: Plugins
---
- `rest2Soap`, `soap2Rest` and `http2xml` reject JSON with a field name that is not a valid XML element name, e.g. `first name` or `$ref`, or that contains a colon. The error message names the field. Before, `rest2Soap` and `soap2Rest` converted names with the prefix `http:` or `xml:` and failed with an XML error for most others, while `http2xml` passed on XML that was not well-formed. If clients send such names, rename the fields before the conversion.
