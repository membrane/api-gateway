---
type: fix
area: WSDL and SOAP
---
- `soapProxy`: the `httpClientConfig` for the WSDL (e.g. credentials or a client certificate) is used only for documents on the WSDL's own scheme, host and port, and on the origins listed in the new `importOrigins`. Imported WSDLs and schemas from other hosts or ports, or over plain HTTP when the WSDL itself is loaded over HTTPS, are loaded with the default HTTP client.
