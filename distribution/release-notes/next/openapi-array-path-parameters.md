---
type: fix
area: OpenAPI
---
- OpenAPI validation accepts array path parameters such as `/items/1,2,3`, with style `simple` and with or without `explode`. The comma-separated items are validated against the array schema and its `items`. Before, every such request was rejected with `... is not of array format.`
- OpenAPI validation accepts object path parameters: `/colors/R,100,G,200`, or with `explode: true` `/colors/R=100,G=200`. The properties are validated against the object schema. A value that is not a list of name/value pairs, or that names a property more than once, is answered with `400 Bad Request`. Before, every such request was rejected with `... is not an object.`
- Header parameters with an array or object schema, e.g. `X-Ids: 1,2,3`, are parsed the same way. An invalid request header is answered with `400 Bad Request`; an invalid response header is reported with `500 Internal Server Error`, as for other response validation errors.
- In array and object path parameters only a literal `,` or `=` separates items, names and values. A percent-encoded one is part of the value: `/items/a%2Cb` is a single item `a,b`. Whitespace in a path item or property, e.g. `%20`, is kept and validated.
- With OpenAPI 3.1 a schema with several types, e.g. `type: [array, string]`, accepts a value that is valid as any of them: `hello` passes as a string even if the array items must be integers. The same holds for each array item and object property: with `type: [string, integer]` and `maxLength: 1`, the item `12` passes as an integer.
