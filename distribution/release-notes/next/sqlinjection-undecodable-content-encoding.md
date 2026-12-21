---
type: breaking
area: Plugins
---
- `sqlInjectionProtection` rejects a JSON, form or text body whose Content-Encoding Membrane cannot decode, e.g. `zstd`, `compress` or several codings like `gzip, gzip`, with `400` for a request and `502` for a response. Before, it scanned the encoded bytes. A single `gzip`, `deflate` or `br` coding is decoded and scanned as before; `identity` counts as not encoded; binary bodies and images are not scanned, so their coding does not matter. With `onDetect: warn` such a body is only logged. Browsers advertise `zstd` in `Accept-Encoding`, which Membrane forwards unchanged. If the backend answers with `zstd`, e.g. Caddy by default, the browser gets a `502` for every scanned response.
