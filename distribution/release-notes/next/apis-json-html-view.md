---
type: feature
area: OpenAPI
---
- `apisJson`: new `html` option. With `html: true`, a request whose `Accept` header prefers `text/html` gets an HTML overview of the APIs.json document, with links to the Swagger UIs, OpenAPI documents and WSDLs of the listed APIs, a filter box, collapsible API sections and a footer linking to Membrane. The page shows the Membrane logo, or the logo set with the new `image` option, which also becomes the `image` of the APIs.json document. Any other request gets the JSON, and so does `?format=json`, which the page links to.
