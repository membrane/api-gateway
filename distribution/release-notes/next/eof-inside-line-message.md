---
type: fix
area: HTTP Transport and Runtime
---
- When a connection ends inside a line of an HTTP message header, the error message gives the number of characters read instead of quoting the line, like the message for a line that is too long.
