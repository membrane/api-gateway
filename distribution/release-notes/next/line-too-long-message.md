---
type: fix
area: HTTP Transport and Runtime
---
- The error for a line of 8192 characters or more no longer contains the line, e.g. in the log of `call` when a backend response has such a line.
