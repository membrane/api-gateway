---
type: breaking
area: Plugins
---
- `apiKeyFileStore`: a line with scopes but no key, e.g. `:admin`, stops the gateway at startup with an error. Add the key before the colon or remove the line.
