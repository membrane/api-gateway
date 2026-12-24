---
type: breaking
area: OpenAPI
---
- OpenAPI validation of the formats `email` and `idn-email`: header forms such as `Joe <joe@example.com>`, comments, surrounding blanks and lists of addresses are rejected with `400`, because they are not a single mailbox. Domains with an underscore, such as `user@my_host.example`, and addresses over the length limits, such as a local part of more than 64 octets, are rejected too. `email` no longer accepts non-ASCII characters; declare such fields with `format: idn-email`.
