---
type: fix
area: Plugins
---
- `xml2Json` without `xmlSchema` converts an empty body that is labelled with a `Content-Encoding` to `{}`, like one without a label. Before, it rejected it. [#4073](https://github.com/membrane/api-gateway/issues/4073)
