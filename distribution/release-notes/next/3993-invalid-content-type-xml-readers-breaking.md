---
type: breaking
area: Plugins
---
- `transform`, `analyser`, `soapOperationExtractor`, `wsSecurity` and the XML Schema, WSDL and Schematron validation of `validator` reject messages with several `Content-Type` fields, even identical ones, or with a `Content-Type` that cannot be parsed: `400` for requests and, except for `soapOperationExtractor`, which only reads requests, `502` for backend responses. Previously, they processed the body as it was. This also affects SOAP 1.2 clients that send a `charset` together with an unquoted `action`, like `application/soap+xml; charset=utf-8; action=http://example.com/op`: the `action` must be quoted. Without a `charset`, such a value is still accepted. [#3993](https://github.com/membrane/api-gateway/issues/3993)
