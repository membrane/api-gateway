---
type: breaking
area: HTTP Transport and Runtime
---
- An HTTP/1 message may have at most 100 header fields. A request with more is answered with `431`, a backend response with more with `502`, and that response is not requested from the same backend again. The trailer section after a chunked body may have at most 100 fields as well; a body with more cannot be read. The limit can be changed with the system property `membrane.core.http.header.maxfields`; `0` or less turns it off.
