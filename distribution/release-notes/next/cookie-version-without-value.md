---
type: fix
area: HTTP Transport and Runtime
---
- A `Cookie` header that starts with `$Version` without `=` (e.g. `$Version; SESSION=abc`) no longer makes reading the request's cookies fail with a 500, e.g. in sessions or the SpEL `cookie` function. The other cookies are read.
