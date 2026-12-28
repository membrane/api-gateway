---
type: breaking
area: Plugins
---
- `chain`, `time` and the `flow` of an operation in `wsdl2openapi`: if the flow is aborted, `abort` blocks, scripts (`groovy`, `javascript`), `log` and `accessLog` inside them now run, as they do directly in the `flow` of an API. To keep a script from running then, put it into a `request` or `response` block. For `wsdl2openapi`, this includes SOAP faults from the service. [#4060](https://github.com/membrane/api-gateway/issues/4060)
