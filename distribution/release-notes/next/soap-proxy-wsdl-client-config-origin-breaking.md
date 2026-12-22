---
type: breaking
area: WSDL and SOAP
---
- `soapProxy`: credentials and the client certificate from `httpClientConfig` are no longer sent to WSDLs and schemas on another scheme, host or port than the WSDL, or to any of them when the WSDL is not loaded over HTTP(S), e.g. from a file. The same applies to a schema configured on a `validator` in the `soapProxy`. Both the `httpClientConfig` of the `soapProxy` and the global one are affected. List the origins that need them under `credentialOrigins`, e.g. `credentialOrigins: [https://schemas.example.com]`.
