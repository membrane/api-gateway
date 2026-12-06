---
type: fix
area: HTTP Transport and Runtime
---
- A backend response with a status or header line of 8192 characters or more is answered with `502` instead of `500`, and that response is not requested from the same backend again.
