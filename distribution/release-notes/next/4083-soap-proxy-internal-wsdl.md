---
type: fix
area: WSDL and SOAP
---
- A `soapProxy` whose WSDL comes from an `internal` API, e.g. `wsdl: internal://cities-api/cities?wsdl`, sends SOAP requests to that API. Before, every SOAP request was answered with `400`. [#4083](https://github.com/membrane/api-gateway/issues/4083)
