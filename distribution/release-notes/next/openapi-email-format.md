---
type: fix
area: OpenAPI
---
- OpenAPI validation of the formats `email` and `idn-email`: a value is checked against the mailbox grammar of RFC 5321 (`email`) and RFC 6531 (`idn-email`) instead of a regular expression for RFC 822 headers. Addresses longer than 254 octets in UTF-8, local parts longer than 64 octets, and domains longer than 253 characters after converting international labels to ASCII are rejected.
