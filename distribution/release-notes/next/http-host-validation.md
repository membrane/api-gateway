---
type: breaking
area: HTTP Transport and Runtime
---
- Requests are answered with `400` if they are HTTP/1.1 (or a later 1.x version) without a `Host` header, have more than one `Host` header, or have a `Host` value that is not `host[:port]` (RFC 9112, section 3.2). HTTP/1.0 requests without `Host` and an empty `Host` are still accepted. Clients and scripts that send raw HTTP/1.1 requests have to send `Host`.
