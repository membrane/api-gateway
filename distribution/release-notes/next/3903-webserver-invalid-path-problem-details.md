---
type: improvement
area: Plugins
---
- `webServer`: a request whose path does not point to a file inside `docBase`, for example one containing `..`, is answered with a Problem Details body titled "Invalid path" and logged at `info`. The status stays 400. Before, the response body was empty.
- `webServer`: a request path with a malformed percent-escape, such as `/a%zz.txt` or `/a%25zz.txt`, is answered with the same 400 "Invalid path" response. Before, the request failed with an exception.
