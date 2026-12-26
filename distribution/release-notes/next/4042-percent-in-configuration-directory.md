---
type: fix
area: Configuration
---
- Files relative to a YAML configuration, e.g. keystores, WSDL and OpenAPI documents, are now found if the name of its directory contains `%`. Before, `conf%41` was read as `confA`, and `100%` stopped the startup [#4042](https://github.com/membrane/api-gateway/issues/4042)
