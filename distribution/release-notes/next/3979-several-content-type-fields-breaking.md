---
type: breaking
area: Plugins
---
- A message with several `Content-Type` fields is rejected when its body is scanned for viruses or read through the decoded body, even if the first field parses or the fields are identical. Before, only the first field was used. `clamAntiVirus` treats such a message as invalid content. Expressions (JSONPath, XPath, SpEL) and the JSON validators and plugins that read the decoded body answer `400` for a request and `502` for a backend response. XSLT, Schematron, XML/WSDL validation and SOAP readers still read the body as before ([#3993](https://github.com/membrane/api-gateway/issues/3993)). A sender must not send several `Content-Type` fields (RFC 9110, section 5.3). [#3979](https://github.com/membrane/api-gateway/issues/3979)
