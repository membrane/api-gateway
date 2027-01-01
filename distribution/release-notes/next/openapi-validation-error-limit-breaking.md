---
type: breaking
area: OpenAPI
---
- OpenAPI validation reports at most 10 errors, plus `"errorsTruncated": true` if there are more, like the JSON Schema validator. If an array has more items than `maxItems` allows, only that is reported and its items are not validated. A `uniqueItems` error lists at most 10 duplicates. JSON pointers and submitted values longer than 500 characters are shortened in the response and in the log.
