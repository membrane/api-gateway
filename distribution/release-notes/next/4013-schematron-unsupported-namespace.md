---
type: improvement
area: Plugins
---
- `validator`: a `schematron` file with an unsupported namespace, e.g. ISO Schematron, is reported at startup with the supported namespace. Before, the error message did not name the cause. [#4013](https://github.com/membrane/api-gateway/issues/4013)
