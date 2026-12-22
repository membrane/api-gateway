---
type: breaking
area: WSDL and SOAP
---
- `soapProxy`: credentials and the client certificate from `httpClientConfig` are no longer sent to WSDLs and schemas on another scheme, host or port than the WSDL, or to any of them when the WSDL is not loaded over HTTP(S), e.g. from a file. This applies to the `httpClientConfig` of the `soapProxy` and to the global one. List the origins that need them under `credentialOrigins`, e.g. `credentialOrigins: [https://schemas.example.com]`.
