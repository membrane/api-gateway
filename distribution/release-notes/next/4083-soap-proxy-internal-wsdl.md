---
type: fix
area: WSDL and SOAP
---
- A `soapProxy` whose WSDL comes from an `internal` API, e.g. `wsdl: internal://cities-api/cities?wsdl`, sends SOAP requests to that API at the path of the WSDL URL, or at the path of the `soap:address` if that URL has no path or only `/`, unless a `target` with a `url` or a `host` is configured. The host and port of the `soap:address` in the WSDL are not used. Its path is still the default `path` of the `soapProxy`. Before, every SOAP request was answered with `400`. [#4083](https://github.com/membrane/api-gateway/issues/4083)
