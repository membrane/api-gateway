---
type: breaking
area: Configuration
---
- `internal`, `kafkaConsumer` and `jmsConsumer` open no port and no longer accept `port`, `ip`, `host`, `path` or `ssl`. A configuration that sets one of them fails to load with `Invalid field '<key>' in <element>` and its location, and the JSON schema no longer offers them. Before, `port`, `ip` and `host` were silently ignored, `path` failed with an internal cast error, and `ssl` built a TLS context that was never used. Remove these keys from such APIs.
