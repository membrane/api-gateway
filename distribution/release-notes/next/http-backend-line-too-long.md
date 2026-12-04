---
type: fix
area: HTTP Transport and Runtime
---
- A backend response with a header line longer than 8192 characters is answered with `502` instead of `500`, and that response is not requested from the same backend again.
