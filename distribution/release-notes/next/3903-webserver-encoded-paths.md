---
type: fix
area: Plugins
---
- `webServer`: with a relative `docBase` in a configuration loaded from a file, a request path with percent-encoded characters is decoded once before the file is looked up and checked against `docBase`. Before, it could be decoded several times.
