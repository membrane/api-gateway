---
type: fix
area: HTTP Transport and Runtime
---
- HTTP/2: on a hot deployment or shutdown, Membrane now waits for running HTTP/2 exchanges like for HTTP/1.1 ones, and interrupts those still running after `forceSocketCloseOnHotDeployAfter`. Before, they kept running with the old configuration. A request that opens a new stream on an HTTP/2 connection while the transport shuts down is refused with RST_STREAM REFUSED_STREAM, so the client can retry it on a new connection.
