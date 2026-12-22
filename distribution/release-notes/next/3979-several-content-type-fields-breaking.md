---
type: breaking
area: Plugins
---
- Messages with several `Content-Type` fields are now rejected when a plugin reads the decoded body as a stream, even if the fields are identical. Previously, only the first field was used. `clamAntiVirus` treats such messages with a nonempty body as invalid content. Expressions (JSONPath, XPath, SpEL) and JSON validators and plugins that propagate the decoding error return `400` for requests and `502` for backend responses. XSLT, Schematron, XML/WSDL validation and SOAP readers fall back to the original body without XOP reassembly, which may cause XML processing to fail ([#3993](https://github.com/membrane/api-gateway/issues/3993)). Plugins that read the decoded body as text, e.g. `replace` and the `json` variable of `javascript`, still use only the first field. Senders must supply at most one `Content-Type` field (RFC 9110, section 5.3). [#3979](https://github.com/membrane/api-gateway/issues/3979)
