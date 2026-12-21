---
type: breaking
area: WSDL and SOAP
---
- `soapProxy`: the `httpClientConfig` for the WSDL no longer applies to imported WSDLs and schemas on another scheme, host or port than the WSDL, or to any import when the WSDL is not loaded over HTTP(S), e.g. from a file. List the origins of such imports under `importOrigins`, e.g. `importOrigins: [https://schemas.example.com]`.
