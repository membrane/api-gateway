---
type: fix
area: HTTP Transport and Runtime
---
- A `Cookie` header that starts with `$Version` without a value no longer makes reading the request's cookies fail with a 500, e.g. in sessions or the SpEL `cookie` function. The `$Version` is ignored and the other cookies are read.
