---
type: fix
area: Plugins
---
- `webServer`: a request path with percent-encoded characters is decoded once before the file is looked up and checked against `docBase`, and a `+` in the path stays a plus. Before, a path could be decoded several times, so `/a+b.txt` or `/a%2Bb.txt` served `a b.txt`, and `/a%2541.txt` served `aA.txt` instead of `a%41.txt`.
