---
type: improvement
area: Configuration
---
- YAML: a syntax error in `apis.yaml` or an included file is now reported in one line with the file, line, column and the problem, followed by the lines before the error with the bad line marked. Before, the parser's message was printed several times together with a stack trace. A line of dashes that is not exactly `---` gets a hint to use `---` as the document separator. The same output is shown by `membrane.sh -t`, and a hot reload logs the message without a stack trace.
