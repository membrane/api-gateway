---
type: breaking
area: WSDL and SOAP
---
- `soapProxy`: a `validator` without a schema now validates against the service of the `soapProxy` only: the one set with `serviceName`, or the first one in the WSDL. A `serviceName` on the `validator` takes precedence. Before, a `validator` without a `serviceName` accepted messages of every service in the WSDL. If one `soapProxy` receives messages of several services, use a `soapProxy` for each service, or set `wsdl` and no `serviceName` on the `validator` to accept messages of all services.
