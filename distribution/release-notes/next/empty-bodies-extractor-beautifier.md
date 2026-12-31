---
type: fix
area: Plugins
---
- `soapOperationExtractor` passes on every empty request, as documented. Before, it answered an empty request that was labelled with a `Content-Encoding` with `400`, and logged an error with a stack trace for other empty XML requests. A chunked request that breaks off is answered with `400`; before, the plugin passed it on. To tell these cases apart, it reads the request into memory.
- `beautifier` never aborts the exchange, as documented. Before, it answered an empty body without a `Content-Length` that was labelled with a `Content-Encoding`, a body that could not be decoded, or a message with several `Content-Type` fields with an error; now it passes them on unchanged. It also no longer replaces a chunked JSON body that breaks off behind the document with the part that arrived, which made the message look complete.
