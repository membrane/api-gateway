---
type: fix
area: HTTP Transport and Runtime
---
- In production mode, a `502` for a backend that resets or closes the connection before its response header is complete now has a log key in `detail`. The server log names the target under that key. Before, a reset left no trace in the log above `debug`.
