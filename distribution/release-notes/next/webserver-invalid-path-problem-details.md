---
type: improvement
area: Plugins
---
- `webServer`: a request whose path does not point to a file inside `docBase`, for example one containing `..`, is answered with a Problem Details body titled "Invalid path" and logged at `info`. The status stays 400. Before, the response body was empty.
