---
type: fix
area: WSDL and SOAP
---
- `soapProxy`: the published WSDL (`?wsdl`, `?xsd=`), the Web Service Explorer and the `validator` load the WSDL and its schemas with the `httpClientConfig` of the `soapProxy`, e.g. its credentials or TLS settings. Before, they used the default HTTP client: with a protected WSDL the proxy started, but publishing and the explorer failed, and a `soapProxy` with a `validator` did not start at all. As with an unprotected WSDL, the `soapProxy` now publishes the protected WSDL and its schemas to its clients: the credentials only authenticate Membrane to the WSDL server.
