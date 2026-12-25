---
type: fix
area: Plugins
---
- `validator`: `schematron` works with a YAML configuration. Before, the gateway did not start. With an XML configuration, the Spring bean `transformerFactory` is now optional. [#4013](https://github.com/membrane/api-gateway/issues/4013)
