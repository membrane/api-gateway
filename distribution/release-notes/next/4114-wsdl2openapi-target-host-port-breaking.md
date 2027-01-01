---
type: breaking
area: WSDL and SOAP
---
- `wsdl2openapi`: a `target` with a `host` is used to call the service, with TLS if the target has `ssl`. Before, the address in the WSDL was called and `host` and `port` were ignored. Without a `port`, 80 is used, or 443 with TLS, not the port in the WSDL. The path is still taken from the WSDL. A `target` with a `url` is not affected. Check `host` and `port`, or remove them to call the address in the WSDL.
- `wsdl2openapi`: if the address in the WSDL starts with `https://` and the `target` has a `host`, but no `ssl`, the service is called without TLS now. Add `ssl` to the `target` to keep TLS. A warning is logged at startup.
- `wsdl2openapi`: a `target` with a `port`, but without `url` and `host`, is a configuration error. Before, the `port` was ignored. Set the `host`, or remove the `port`.
- `wsdl2openapi`: a `target` with an empty `host`, but without `url`, is a configuration error. Before, the `host` was ignored.
- `wsdl2openapi`: a `target` with `ssl`, but without `url` and `host`, is a configuration error if the address in the WSDL starts with `http://`. Before, the service was called with TLS. Set the `url` of the `target` to the `https://` address of the service to keep TLS, or remove `ssl` to call it without TLS.
