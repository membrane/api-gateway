---
type: fix
area: OpenAPI
---
- OpenAPI validation of XML and `multipart/form-data` bodies: when several schemas apply to the same value, e.g. a property and a matching `patternProperties` entry, the value is converted to a type that all of them accept, independent of their order. Before, a value like `1` for a property of type `[string, number]` that also matched a pattern of type `integer` could be converted to the text `"1"` and rejected as not an integer.
