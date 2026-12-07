---
type: fix
area: OpenAPI
---
- OpenAPI validation accepts array path parameters such as `/items/1,2,3`, with style `simple` and with or without `explode`. The comma-separated items are validated against the array schema and its `items`. Before, every such request was rejected with `... is not of array format.`
