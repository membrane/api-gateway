---
type: breaking
area: Plugins
---
- `rest2Soap` and `soap2Rest` answer a message whose body cannot be read, e.g. because it cannot be decoded with its `Content-Encoding` or is chunked and breaks off, like other plugins: `400` for a request, with the problem type `https://membrane-api.io/problems/user/body-decoding` if it cannot be decoded, and `502` with the type `https://membrane-api.io/problems/gateway` for a backend response. Before, they reported a conversion error with the type `https://membrane-api.io/problems/user`, for a backend response with `500`, or converted a chunked body that broke off behind the document as if it were complete. For `rest2Soap`, a backend response with an invalid `Content-Type` is answered with `502`, too. Clients, dashboards and alerts that match on the status or the type have to be updated.
