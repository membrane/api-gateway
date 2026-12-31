# Membrane API Gateway Tutorials

Learn how to configure APIs with Membrane through a set of simple, hands-on tutorials.


## [Getting Started](getting-started)

The 'Getting Started' tutorial takes about 15 minutes. After finishing it, you will be able to set up the API Gateway and handle common API Gateway use cases.

Complete this tutorial before moving on to the JSON or XML tutorials.


## [JSON](json)

This tutorial builds on 'Getting Started'. It explains how to read, create and transform JSON data, how to use JsonPath to extract information or compute values, and how to validate JSON against a JSON Schema.


## [XML](xml)

If your APIs use XML as input or output, this tutorial provides useful configurations and patterns for working with XML.


## [Advanced](advanced)

Learn how to use Membrane in more advanced scenarios. Topics include path rewriting, scripting, conditions and more.


## [Error Handling](error-handling)

Control what clients see when a request fails. Covers problem details, custom error messages,
backend errors, SOAP faults and backends that are not reachable.


## [Scripting](scripting)

Extend Membrane with Groovy scripts, e.g. to sign messages with an HMAC and verify the signature.


## [Extending Membrane](extending-membrane)

Write your own interceptors in Java, build them with Maven and use them in the flow of an API,
or embed Membrane into your own Java application.


## [Routing](routing)

Route API traffic with Membrane, e.g. as an outgoing API gateway that controls which headers
leave your network when internal clients call external APIs.


## [Load Balancing](loadbalancing)

Distribute requests across backend nodes. Covers round robin, adding and removing nodes at
runtime, sticky sessions, multiple balancers, and health checks.


## [Forward Proxy](forward-proxy)

Use Membrane as a classic HTTP forward proxy that forwards to whatever host the client's
own request names, including tunneling HTTPS traffic to a TLS-protected backend.


## [Orchestration](orchestration)

Combine several API calls in one flow: loop over JSON arrays, call other APIs, authenticate
against a login API, and call APIs periodically with a scheduler.


## [Logging](logging)

Configure Membrane's log output, e.g. as JSON for log aggregators, and write access logs.


## [Operation](operation)

Run and observe Membrane in production. 


## [Docker](docker)

Run Membrane in Docker with your own configuration: mount it into the official image, start it
with Docker Compose, build your own image, and configure it with environment variables.


## [Server-Sent Events](sse)

Proxy a Server-Sent Events (SSE) stream and watch it in a browser-based debugger.


## [WebSockets](websockets)

Proxy a WebSocket connection that pushes live data from a backend to a web page, and log every message.


## [AI / MCP](mcp)

Expose Membrane as an MCP server for AI clients, inspect recent API traffic, restrict MCP tools, and protect the endpoint with an API key.


## [LLM Gateway](llm-gateway)

Put Membrane in front of an LLM provider's chat API (OpenAI, Claude, or Gemini). Share one
provider key among many clients, enforce token and model policies, and issue per-user API keys
with their own token quotas.


## [SSL/TLS](ssl-tls)

Terminate TLS with your own certificate, share one TLS configuration between several APIs, or
forward encrypted connections to the backend untouched and route them by their TLS server name.


## [Security](security)

Protect an API against common threats. Covers Basic Authentication, access control lists, form
validation, and JSON/XML/GraphQL/SQL-injection protection.


## [CORS](cors)

Let browsers call your APIs from other origins. Covers preflight requests, and restricting
origins, methods and headers.


## [JWT](jwt)

Issue signed JSON Web Tokens and protect an API by validating them. Covers Bearer tokens, signature/expiry/audience checks, and enforcing scopes from an OpenAPI document.


## [API Keys](api-keys)

Secure an API with API keys. Covers simple key validation, scope-based access control, deriving
key requirements from an OpenAPI document, and storing keys in PostgreSQL or MongoDB.


## [Rate Limiting](rate-limiting)

Limit how many requests a client may send per time period. Covers limits per client IP, API key or
JSON field, a global limit for all APIs, and different limits per scope.


## [OAuth2](oauth2)

Run a complete OAuth2 setup with Membrane acting as both the authorization server and the
token-validating gateway. Covers client credentials, password flow, automatic token renewal,
and a distributed issuer/validator setup.


## [SOAP Web Services (Legacy)](soap)

If you need to integrate legacy SOAP Web Services, this tutorial provides examples and practical guidance.


## [WSDL to OpenAPI](wsdl-to-openapi)

Expose a legacy SOAP/WSDL web service as a REST/OpenAPI API. Covers automatic and manual
per-operation conversion, how XSD constructs map to OpenAPI, and how SOAP faults become problem
details documents.


## [SOAP/REST Converter](soap-rest-converter)

Transform requests and responses between REST/JSON and SOAP/XML by hand, with templates and
Groovy scripts. Covers converting REST calls to SOAP and back, JSON/SOAP array conversion in
both directions, and SOAP fault handling.


## [Web Services Security](web-services-security)

Secure SOAP messages with WS-Security: add and validate a `wsse:UsernameToken`, a `wsu:Timestamp`, and a `ds:Signature`, and encrypt the body with XML Encryption.


## [OpenAPI](openapi)

Serve an OpenAPI description, validate requests against it, rewrite the server URLs it advertises
at `/api-docs` (automatically, or with explicit values for a deployment behind a reverse proxy), and learn the
features added in OpenAPI 3.2, such as the QUERY method.

## [API Discovery](discovery)

Publish all APIs deployed on the gateway as an APIs.json catalog, with links to their OpenAPI
documents, and select the listed APIs by tag.


## [Commercial Extensions: JMS](commercial-extensions)

Send messages to JMS queues and process messages from queues, e.g. with Apache Artemis, ActiveMQ or IBM MQ.
These tutorials need a commercial extension from predic8, which is not part of the Membrane distribution.


## [Miscellaneous](misc)

Topics that don't fit elsewhere, e.g. testing how robust API clients are with greasing.

---

## Start Membrane with Docker

To run the tutorials via Docker, use the `run-docker.sh` (Linux/macOS) or `run-docker.cmd` (Windows) script instead of `membrane.sh`.

**Important:** Always run the script from the directory that contains the tutorial yaml.

Ports 2000-2010, 8443 (TLS) and 9000 (admin console) are published. For a tutorial listening on another port, add it with `MEMBRANE_DOCKER_OPTS`, e.g. `MEMBRANE_DOCKER_OPTS="-p 3128:3128" ./run-docker.sh -c 10-Forward-Proxy.yaml` (Windows: `set "MEMBRANE_DOCKER_OPTS=-p 3128:3128"` first). `JAVA_OPTS` from your environment is passed on to the JVM in the container.

## Windows

The commands in the tutorials work in a Linux/macOS shell and in the Windows Command Prompt (`cmd`). Where they differ, a tutorial shows both variants, each under its own label line.

Use the Command Prompt rather than PowerShell for the `curl` commands. Windows PowerShell maps `curl` to `Invoke-WebRequest`, and PowerShell does not treat `\"` inside a request body as an escaped quote. To start a script in PowerShell, prefix it with `.\`, e.g. `.\membrane.cmd -c 10-First-API.yaml`.

## Questions and Feedback

If you have questions, feedback or run into any issues, we’re happy to help.
You can also join the Membrane discussions on GitHub:

https://github.com/membrane/api-gateway/discussions
