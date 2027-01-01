---
type: breaking
area: Plugins
---
- `formValidation` returns all errors as problem details: as JSON or XML, or as an HTML page if the client prefers `text/html`, as browsers do. Before, an invalid value was answered with an HTML page for every client. Clients that read this page have to be updated.
- `formValidation` answers forms that cannot be read reliably with `400`. Forms sent by browsers are not affected. Other clients may have to be changed if they send:
  - a form, or a body without a Content-Type, with a Content-Encoding such as `gzip`. Send it uncompressed.
  - a charset other than UTF-8, US-ASCII, ISO-8859-1 or windows-1252
  - a parameter name or a checked value with non-ASCII characters in a form that declares a charset other than UTF-8. Send it as UTF-8.
  - an ambiguous Content-Type, or one from which the boundary cannot be read clearly
  - a checked parameter whose name starts with whitespace or contains a NUL character
  - a multipart body with a nested multipart, a part encoded with `base64` or `quoted-printable`, or content after the closing delimiter
  - a multipart body with a part whose field name is missing, is not clear, or contains an encoded word (RFC 2047), or whose file name contains `\"`. Send a double quote in a file name as `%22`.
- `formValidation` rejects SOAP messages with attachments, because their parts have no field name. Do not use the plugin on APIs that receive such messages.
- Plugins that read the parts of a multipart body, such as `jsonProtection`, `xmlProtection`, `llmGateway`, `clamav` and plugins that read SOAP messages with XOP attachments, reject a body if a line of a part header does not end with CRLF, if a boundary delimiter at the start of a line does not follow a CRLF, or if the boundary contains characters other than printable ASCII. RFC 2046 allows none of these.
