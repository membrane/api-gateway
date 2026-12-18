---
type: fix
area: HTTP Transport and Runtime
---
- HTTP/2 client: a stream opened while the backend changes SETTINGS_INITIAL_WINDOW_SIZE gets the new window. Before, it could keep the old one and send more DATA than the backend allowed, which the backend could answer by closing the connection.
