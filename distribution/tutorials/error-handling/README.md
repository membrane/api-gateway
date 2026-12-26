# Error Handling Tutorial

Control what clients see when a request fails.

Errors come from two places, and each is handled in its own block:

| Error | Example | Handle it in |
|---|---|---|
| Raised in the gateway | Validation failed, backend not reachable | `abort` |
| Sent by the backend | Status 500, SOAP fault | `response` |

Before you start, make sure you have completed the
[Getting Started](../getting-started) tutorial.

To begin, open [10-Problem-Details.yaml](10-Problem-Details.yaml) and follow the instructions in the file.

For handling errors with Groovy, see [90-Groovy-Abort.yaml](../scripting/90-Groovy-Abort.yaml) and
[95-Groovy-Abortion-Reason.yaml](../scripting/95-Groovy-Abortion-Reason.yaml).
