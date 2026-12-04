---
type: fix
area: WSDL and SOAP
---
- `soapProxy` with a `path`: a request with duplicate slashes or path parameters in the configured part of the path, e.g. `/eu//soap` or `/eu;x=1/soap` for `path: /eu/soap`, is now forwarded to the endpoint path from the WSDL. Before, it was forwarded with its path unchanged. Path parameters of the last segment and the rest of the path are kept, as before.
