---
type: fix
area: Plugins
---
- Form parameters whose value contains a raw CR or LF are no longer dropped when a form body is parsed. `sqlInjectionProtection` now scans them, and plugins that read form parameters see them. Plugins that need a well-formed form, such as `formValidation`, used to fail such a request with `500`; they now check the value like any other.
