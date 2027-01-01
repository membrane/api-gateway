---
type: security
area: Plugins
---
- `login`: headers for the backend that come from user attributes such as `headerX-Role` are handled the same way for all users. If the columns of the table of a `jdbcUserDataProvider` cannot be read at startup, requests are answered with `500` until the database is available. Custom user data providers should implement `getAttributeNames()`; a warning is logged if they do not.

