---
type: fix
area: HTTP Transport and Runtime
---
- HTTP/2: a frame too short for the fields its type and flags require, e.g. an RST_STREAM with 3 bytes, now closes the connection with GOAWAY FRAME_SIZE_ERROR (RFC 9113 §4.2). Before, it failed with an internal exception and the connection was closed without GOAWAY.
