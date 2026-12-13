---
type: feature
area: Configuration
---
- New `configuration: jsonLimits` sets the maximum string length and nesting depth for JSON in message bodies, for all APIs. Use it for APIs that send values over 20,000,000 characters, e.g. files as Base64 strings, or to lower the limits. OpenAPI and JSON Schema validation, JSONPath, SpEL, scripts, `json2Xml`, JSON-RPC, MCP and GraphQL use these limits. JSON from tokens, identity providers and configuration files keeps the defaults. [#3878](https://github.com/membrane/api-gateway/issues/3878)
