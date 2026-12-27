---
type: breaking
area: Plugins
---
- `jwtSign`: a body with input after the JSON object, e.g. `{"a":1} {"b":2}`, is rejected. Before, only the first object was signed and the rest was ignored. [#4024](https://github.com/membrane/api-gateway/issues/4024)
- `jwtSign`: problem details for a body that is not a JSON object, or not valid JSON, have the type `https://membrane-api.io/problems/user` for requests and `https://membrane-api.io/problems/internal` for responses. Before, their type was `https://membrane-api.io/problems/security`. [#4024](https://github.com/membrane/api-gateway/issues/4024)
