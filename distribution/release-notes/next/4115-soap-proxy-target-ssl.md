---
type: fix
area: WSDL and SOAP
---
- `soapProxy`: `ssl` of the `target`, e.g. a truststore or a client certificate, is used if the address in the WSDL starts with `https://`. Before, it was replaced by default settings.
- `soapProxy`: a `target` with an `http://` `url` can be used if the address in the WSDL starts with `https://`. Before, the `url` was called with TLS and the request failed.
