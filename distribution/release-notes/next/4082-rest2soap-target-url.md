---
type: fix
area: WSDL and SOAP
---
- `rest2Soap` works with a target `url`: the SOAP request is sent to the `soapURI` of the mapping, or to the `url` if that has a path. Before, the call failed with a target `url`, or went to `host` if both were set. [#4082](https://github.com/membrane/api-gateway/issues/4082)
