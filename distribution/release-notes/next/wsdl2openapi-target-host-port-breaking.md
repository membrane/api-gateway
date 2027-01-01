---
type: breaking
area: WSDL and SOAP
---
- `wsdl2openapi`: a `target` with `host` and `port` is used to call the service, with TLS if the target has `ssl`. Before, the address in the WSDL was called and `host` and `port` were ignored. The path is still taken from the WSDL. A `target` with a `url` is not affected. Check `host` and `port`, or remove them to call the address in the WSDL.
- `wsdl2openapi`: a `target` with `ssl`, but without `url` and `host`, is a configuration error if the address in the WSDL starts with `http://`. Set the `url` of the `target` to the `https://` address of the service, or remove `ssl`.
