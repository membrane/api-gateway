---
type: fix
area: Configuration
---
- `classpath:` locations are decoded once before the resource is loaded, like file locations. A resource with a space in its name, for example an XSD or WSDL import or a file in a `webServer` with a `classpath:` `docBase`, is now found. [#3907](https://github.com/membrane/api-gateway/issues/3907)
- `webServer`: with an `http:` `docBase`, the backend decodes the request path only once. Before, `/a%2541.txt` fetched `aA.txt` instead of `a%41.txt`. An encoded `?` or `#` in the path could cut off the rest of the file name, and a second `#` was rejected with 400.
- `webServer`: a file whose name contains a character that a URI may not contain, like `[`, `{`, `^`, `|` or a non-ASCII character such as `é`, is served instead of being rejected with 400. With an `http:` `docBase`, the backend gets such characters percent-encoded, non-ASCII ones as UTF-8.
- WAR deployment: locations in the web application, like a `webServer` `docBase` or an XSD or WSDL import, are decoded once before they are loaded from the servlet context. A file whose name contains a space, `+`, `#`, `?` or a non-ASCII character is found.
