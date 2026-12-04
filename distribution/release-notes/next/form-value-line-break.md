---
type: fix
area: Plugins
---
- Form parameters whose value contains a raw CR or LF are no longer dropped when a form body is parsed. `sqlInjectionProtection` now scans them, and plugins that read form parameters see them.
