---
type: improvement
area: HTTP Transport and Runtime
---
- When a flow ends without a response and the API has no `target`, the error message says so and names both ways out: end the flow with `return` or configure a `target`. Before, it said that the request path or the `Host` header was malformed.
