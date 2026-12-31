# Utility classes in `core`

Check here before writing a new helper or when refactoring. Class-level summaries only — open the class for the exact
signatures. Paths are relative to `core/src/main/java/com/predic8/membrane/core/` unless noted.
Keep this file in sync when adding, renaming or removing a util class.

## Text and strings (`util/text/`)

| Class | Purpose |
|---|---|
| `StringUtil` | Truncate/tail, mask non-printable chars, add line numbers, split by comma, `yes`/`no` flag parsing, last element of a comma list |
| `TextUtil` | Charset lookup, encoding detection from byte order mark or zero-byte pattern (`detectEncoding`), strip a leading byte order mark from a decoded string (`withoutByteOrderMark`), XML pretty-print, glob→regex, English list ("a, b and c"), capitalize, escape quotes, escape values for log lines (`escapeForLog` for quoted fields, `escapeControlCharsForLog` for untrusted values inside a message), multiline indent handling (`unifyIndent`, `getLines`) |
| `SerializationUtil`, `SerializationFunction` | Pick a serializer by mime type or `Serialization`; path/header value encoding |
| `ToJsonSerializer`, `ToTextSerializer`, `ToURLSerializer`, `ToXMLSerializer` | `Object` → JSON / plain text / URL-encoded / XML string |
| `TerminalColors` | ANSI colors for console output, with global enable/disable |
| `util/StringList` | Parse comma-separated strings into `List`/`Set` |
| `util/TemplateUtil` | Detect template markers (`${...}`) in a string |

## HTTP, URI and URL (`util/`)

| Class | Purpose |
|---|---|
| `HttpUtil` | Line reading, `X-Forwarded-For`, GMT date format, header creation, HTML error responses, status code messages, idempotent-method check, cross-origin (CSRF) check, token/whitespace char classes, `isToken`, `containsWhitespace` (incl. NEL) |
| `MediaTypeUtil` | Most specific matching media type from a set |
| `ContentTypeDetector` | Effective content type of a `Message` |
| `http/SSEParser` | Incremental Server-Sent Events parser (`SSEEvent` with `json()`) |
| `URI`, `URIFactory` | Membrane's own URI type and its configurable factory (illegal characters, backslashes); use instead of `java.net.URI` where lenient parsing is needed |
| `URIUtil` | File path ↔ file URI conversion, the local file a resolver location names (`toLocalPath`), path-char encoding, path decoding that keeps `+` (`decodePath`), normalization, scheme check that ignores drive letters (`startsWithUriScheme`) |
| `URIValidationUtil` | RFC 3986 character classes, percent-encoding check, host/port validation and `host[:port]` parsing |
| `URLUtil` | Authority, path+query, name component, port of a URL; scheme and authority of a URL reference as a browser reads it (`getSchemeAndAuthority`, for open-redirect checks); URL without user name and password (`removeUserInfo`) |
| `URLParamUtil` | Query/form parameters from an `Exchange`; build, parse and encode query strings; mask query values for logging |
| `UrlNormalizer` | Normalize a base URL |
| `UriIllegalCharacterDetector` | Detect illegal characters in URIs |
| `WebServerUtil` | Content type by file extension for static serving |
| `StompUtil` | STOMP CONNECT/STOMP frame check; whether an exchange became a tunnel without an HTTP response |
| `ip/IPv6Util` | IPv6 address validation |

## Messages, SOAP, JSON, XML

| Class | Purpose |
|---|---|
| `util/MessageUtil` | Message body as stream/bytes, decompression |
| `util/SOAPUtil` | SOAP detection/analysis (1.1 and 1.2), build SOAP faults, extract fault details and body |
| `util/SOAPEnvelopeReader` | Package-private; reads a message event by event for `SOAPUtil.analyseSOAPMessage` and `validateSOAPEnvelope` (envelope structure and well-formedness checks) |
| `util/soap/SoapVersion`, `util/soap/WSDLUtil` | SOAP version constants; rewrite relative WSDL paths |
| `util/wsdl/parser/*` | Lightweight WSDL model (`Definitions`, `Binding`, `Operation`, `Port`, ...) |
| `util/json/JsonUtil` | Body as JSON text with the encoding detected from the content, ignoring a `charset` parameter and rejecting malformed bytes (`getJsonText`), read the body as exactly one JSON value (`readJson`), parse body to `ObjectNode`, read exactly one JSON value (`readSingleValue`, errors with line/column as `InvalidJsonException`), set JSON body, scalar → `JsonNode`, escape JSON Pointer segment (RFC 6901) |
| `util/json/JsonToXml` | JSON → XML conversion |
| `util/json/JsonReadLimits` | Jackson read limits for message-body JSON from `configuration: jsonLimits`; `limited(...)` gives a mapper/reader that is rebuilt when they change, `jsonFactory()` for per-call parsers. Use it for every parser that reads a body |
| `util/xml/XMLUtil` | XML operations (parsing, namespaces, XPath); `newSerializer()` for DOM → text/bytes (JDK serializer, use instead of `TransformerFactory.newInstance()`) |
| `util/xml/XMLEncodingUtil` | XML character encoding |
| `util/xml/NormalizeXMLForJsonUtil` | Normalize XML for JSON conversion |
| `util/xml/schema/XmlSchemaMapping` | XSD-driven XML ↔ JSON conversion of whole documents (`xml2Json`/`json2Xml` with `xmlSchema`) |
| `util/xml/schema/XsdToSchema` | XSD declarations → OpenAPI schemas (WSDL message parts: `interceptor.soap2json.WsdlPartsToSchema`) |
| `util/xml/schema/Xml2JsonMapper`, `Json2XmlTransformer` | XML element → JSON and JSON → XML element, following an XSD-derived schema |
| `util/xml/schema/XsdDomUtil`, `XsdContentModel` | XSD DOM traversal: name/type resolution across imports and includes, content models |
| `util/MapNamespaceContext` | `NamespaceContext` backed by a map (XPath) |
| `config/xml/XmlConfig.global`, `localOrGlobal` | The global `xmlConfig` from `components`, or a local one that replaces it (XPath namespaces) |
| `util/LSInputImpl` | `LSInput` implementation for schema resolvers |

## Collections, bytes, errors, concurrency

| Class | Purpose |
|---|---|
| `util/CollectionsUtil` | Concat lists, iterator → list, lowercase set, join |
| `util/Pair` | Simple `record Pair<A, B>` |
| `util/ByteUtil` | Read exact byte counts, drain streams, bit get/set |
| `util/ExceptionUtil` | Root cause, cause matching, message chain, peer-disconnect detection |
| `util/functionalInterfaces/ExceptionThrowingConsumer` | Consumer that may throw |
| `util/Timer`, `TimerManager`, `TimerTaskUtil` | Scheduling periodic/one-shot tasks, `Runnable` → `TimerTask` |
| `util/ConfigurationException` | Config errors (see the `config-error-handling` skill) |
| `util/EndOfStreamException` | Signals an unexpected end of stream |

## Files, OS, network, security, misc

| Class | Purpose |
|---|---|
| `util/FileUtil` | Read/write streams, xml/json file detection, slash handling, resolve, directory part |
| `util/OSUtil` | OS detection, backslash fixing, Windows path detection |
| `util/NetworkUtil` | IPv4/IPv6 helpers (brackets, host header without port, IP literal detection and parsing without DNS, dotted quad, CIDR prefix match) |
| `util/DNSCache` | Cached reverse DNS lookups |
| `util/SecurityUtils` | Password hash helpers (`crypt`-compatible, salt extraction) |
| `util/security/BasicAuthenticationUtil` | Parse/create `Authorization: Basic` headers |
| `util/DateAndTimeUtil` | Pretty-print time spans, parse configured ISO dates |
| `util/Util` | Grab bag: line count, socket shutdown, thread pool, split by comma |
| `util/SystemPropertyUtil` | Tuning settings from JVM system properties; positive integer with default, invalid value names the property |
| `util/ClassFinder` | Classpath scanning |
| `util/ExtensionLoader` | Create the implementation of an optional Membrane extension (Kafka, JMS) by class name; `ConfigurationException` if missing |
| `util/ComparatorFactory` | Comparators for admin-console statistics tables |
| `util/BeanDefinitionBasePathUtil` | Resolve base location of a Spring bean definition |
| `util/MemcachedConnector`, `util/RedisConnector` | Cache backends |
| `util/DLPUtil` | Data-loss-prevention trace warning |

## OpenAPI (`openapi/util/`)

| Class | Purpose |
|---|---|
| `OpenAPIUtil` | API id/version, 3.x vs Swagger 2 detection, path/parameter/property lookup, explode/query checks |
| `SchemaUtil` | `$ref` resolution, effective type, decoding schema for several applying schemas, string/array/scalar/object checks, item schema by position (`prefixItems`/`items`), parse scalar by schema, cached `patternProperties` regexes (invalid → `OpenAPIParsingException`) |
| `UriUtil` | Trim/ensure slashes, strip query, rewrite URL parts (not the same as `util/URIUtil`) |
| `Utils` | Format validators (UUID, e-mail, date, IP, ISO codes, ...), stream/string conversion, exact decimal conversion and divisibility, validator request/response builders |
| `EmailAddressFormat` | Linear-time check of the `email` (RFC 5321) and `idn-email` (RFC 6531) formats, used by `Utils.isValidEMail`/`isValidIdnEMail` |
| `UriTemplateMatcher` | Match request paths against OpenAPI URI templates |
| `UriTemplate` | Precompiled URI template (OpenAPI path templating, optionally regex literal parts); non-throwing match for hot paths (routing, validation), decoded or undecoded parameter values |
| `OpenAPI32Parser` | OpenAPI 3.2 parsing shim |
| `ObjectHolder` | Mutable holder for lambdas |

## Test helpers (`core/src/test/java/com/predic8/membrane/core/`)

| Class | Purpose |
|---|---|
| `util/HttpTestUtil` | Raw HTTP text → `InputStream` for parser tests |
| `util/StringTestUtil` | `InputStream` from string, CRLF normalization |
| `util/InvalidContentType` | Several or unparsable Content-Type fields, and assertions that an interceptor answers them with 400 (request) or 502 (response) |
| `util/EmptyGzipBody` | Empty bodies labelled as gzip (Content-Length 0, chunked, until close), and assertions that an interceptor passes them on |
| `util/BrokenOffChunkedBody` | Chunked bodies that end within a chunk, inside or behind the document, and assertions that an interceptor answers them with 400 (request) or 502 (response) |
| `util/UndecodableBody` | Bodies that are not gzip or a truncated gzip stream (plain or an XOP package) despite their Content-Encoding, and assertions that an interceptor answers them with 400 (request) or 502 (response) |
| `util/ProblemDetailsTestUtil` | Parse a `Response` into `ProblemDetails` |
| `util/RecordingServerTestUtil` | Throw-away server that records whether it was called |
| `transport/http/RecordingBackend` | Raw backend that answers with a fixed response and records the connection each request arrived on, to test connection reuse |
| `util/NetworkTestUtil` | `freePort()`: an OS-assigned free port for tests that cannot bind `new ServerSocket(0)` themselves |
| `util/ThreadTestUtil` | `liveTimerThreads()`: the live `Timer-N` threads, for diffing before/after to detect leaked timers |
| `openapi/util/JsonTestUtil` | Build `JsonNode`/bytes from maps in tests |
| `openapi/util/OpenAPITestUtils` | Load/parse OpenAPI resources, create proxies from specs |
