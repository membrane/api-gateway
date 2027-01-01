---
type: fix
area: Plugins
---
- `formValidation` checks the fields of the query string and of the form body, also if a request has both, and every value of a repeated field. It reads `multipart/form-data` and other multipart types as well as `application/x-www-form-urlencoded`. A body without a Content-Type is checked like an `application/x-www-form-urlencoded` one, if it can be read as a form.
- `formValidation` no longer answers a request with a repeated field with `500`. It passes if every value is valid, otherwise it is answered with `400`. Invalid percent-encoding is answered with `400` instead of `500` as well.
- The error response of `formValidation` names the field, but no longer contains the rejected value and the expression.
