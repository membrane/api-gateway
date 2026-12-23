---
type: fix
area: Plugins
---
- `greaseJson`: messages containing JSON objects with fewer than two fields, e.g. `{"address": {}}`, are now processed. Before, shuffling the fields of such an object did not finish.
- `greaseJson`: all objects in a JSON document are greased, including those in top-level and nested arrays. JSON without objects and empty bodies are passed through unchanged. Before, a message without an object at the top level failed with a 500.
- `greaseJson`: compressed messages (gzip, deflate, Brotli) are greased and sent on uncompressed. Before, they were passed through ungreased. A body that cannot be decompressed is now rejected.
- `greaseJson`: a body with input after the JSON value is passed through unchanged. Before, that input was dropped.
- `greaser`: the `X-Grease` header is only added to messages that were changed.
