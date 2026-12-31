---
type: fix
area: WSDL and SOAP
---
- `soap2Rest` works with a `target` that has a `host` and `port`, or a `url` without a path. Before, every request failed with an internal error.
