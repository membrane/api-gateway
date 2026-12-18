---
type: fix
area: HTTP Transport and Runtime
---
- HTTP/2: the CONTINUATION frames of a header block larger than the peer's maximum frame size (16 KiB by default) now always follow its HEADERS frame directly (RFC 9113 §6.10). Before, a WINDOW_UPDATE, PING or SETTINGS acknowledgement, or DATA of another stream, sent at the same time could get in between, and the peer closed the connection with PROTOCOL_ERROR, failing every request on it.
