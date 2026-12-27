---
type: fix
area: WSDL and SOAP
---
- `soapProxy`: when loading the WSDL and the WSDLs and schemas it references, credentials and the client certificate from `httpClientConfig` are sent only to the WSDL's own scheme, host and port, and to the origins listed in the new `credentialOrigins`. All other settings, e.g. proxy, trust store and timeouts, apply to every origin as before.
