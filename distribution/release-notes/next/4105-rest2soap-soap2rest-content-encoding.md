---
type: fix
area: Plugins
---
- `rest2Soap` requests and `soap2Rest` responses that are neither XML nor JSON, e.g. forms or plain text, are decoded according to their `Content-Encoding` before the conversion. Before, the compressed bytes were copied into the document for the stylesheet, and the conversion failed.
