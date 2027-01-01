---
type: fix
area: Plugins
---
- `apiKeyFileStore`: lines that contain only whitespace and indented comments are ignored, as documented. A file with several of them no longer fails to load with a duplicate key error.
- `apiKey`: a blank value in the header, query parameter or expression is treated like a missing key. The next extractor is tried, and if none finds a key, the request is answered with `401` instead of `403`.
- `apiKeyFileStore`: a byte order mark at the start of the file and no-break or zero-width spaces around a key are ignored. A key in the first line of a file with a byte order mark now works.
- `apiKeyFileStore`: errors in the key file name the file and the line number. The message for a duplicate key no longer contains the key.
