---
type: fix
area: HTTP Transport and Runtime
---
- HTTP/2 client: a backend response is checked like a request (RFC 9113 §8.2.2, §8.1.1). A response with a connection-specific field (`connection`, `keep-alive`, `proxy-connection`, `transfer-encoding`, `upgrade` or `te`), with an invalid or conflicting `content-length`, or that declares content but ends with its headers fails its call with a stream reset, like other malformed responses. The call is not retried on the same node, and the client gets a 502. DATA before the final response, also after an interim response, fails the call too. A body that is longer or shorter than its `content-length` fails to read. Responses to HEAD and 204 or 304 responses may still declare a `content-length`, but their body must be empty. Before, such fields were taken over, e.g. a `transfer-encoding` decided how the response was framed when it was forwarded over HTTP/1.1.
