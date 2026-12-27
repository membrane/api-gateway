---
type: fix
area: WSDL and SOAP
---
- `soapProxy`: a `validator` without a schema nested in another plugin of the flow, e.g. in `if`, now validates against the WSDL of the `soapProxy`, like one directly in the flow. Before, the `soapProxy` did not start.
