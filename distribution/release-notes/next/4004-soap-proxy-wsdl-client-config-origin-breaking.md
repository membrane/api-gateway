---
type: breaking
area: WSDL and SOAP
---
- `soapProxy`: credentials and the client certificate from `httpClientConfig` are no longer sent to WSDLs and schemas on another scheme, host or port than the WSDL, or to any of them when the WSDL is not loaded over HTTP(S), e.g. from a file. The same applies to a schema configured on a `validator` in the `soapProxy`. Both the `httpClientConfig` of the `soapProxy` and the global one are affected. List the origins that need them under `credentialOrigins`, e.g. `credentialOrigins: [https://schemas.example.com]`.
- `soapProxy`: a `validator` nested in another plugin of the flow, e.g. in `if`, now loads its schema with the `httpClientConfig` of the `soapProxy` if there is one, including its proxy and TLS settings, like a `validator` directly in the flow. Before, it used the global one.
- `soapProxy`: a `validator` without a schema that is shared by several APIs, e.g. as a component, is now a configuration error if they are not all `soapProxy`s with the same WSDL and service. A `serviceName` on the `validator` counts as the service for all of them. Before, it could validate the messages of all of them against the WSDL of the first `soapProxy`. Use a separate `validator` for each WSDL and service.
