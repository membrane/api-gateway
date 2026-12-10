---
type: improvement
area: Configuration
---
- YAML: a syntax error in `apis.yaml` or an included file is now reported in one line with the file, line, column and the problem, followed by the lines before the error with the bad line marked. Before, the parser's message was printed several times together with a stack trace. A line of dashes that is not exactly `---` gets a hint to use `---` as the document separator. The same output is shown by `membrane.sh -t`, and a hot reload logs the message without a stack trace.
- Configuration errors: the excerpt of the configuration now also marks a list entry that is a plain value, such as an `include` path. Before, it printed an internal placeholder instead.
- Configuration errors: if the message leaves out the reason, for example "Could not read included file" for a file that is not UTF-8 or not readable, a `Root cause:` line now gives it, on startup and with `membrane.sh -t`.
