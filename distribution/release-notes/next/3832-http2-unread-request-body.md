---
type: fix
area: HTTP Transport and Runtime
---
- HTTP/2: when Membrane answers a request before reading its body, e.g. `limit` with 413 or an authentication plugin with 401, it now ends the client's upload with RST_STREAM NO_ERROR after the complete response (RFC 9113 §8.1). Before, the stream stayed open: the client waited for flow-control window that never came, and the stream counted against the connection's concurrent stream limit, so repeated rejections made further requests on the connection fail with REFUSED_STREAM.
- HTTP/2 client: when a response body from an HTTP/2 backend fails, e.g. because `limit` stops reading it, the stream is cancelled, as the HTTP/1.1 connection is closed in that case. HEADERS that arrive for a stream already closed, e.g. a response to a cancelled call, are ignored instead of closing the connection.
