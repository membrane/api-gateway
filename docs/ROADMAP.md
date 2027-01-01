# Membrane Roadmap

## Priority 1
- docker documentation:
  - Look what is already there somewhere
  - Creating docker image for Membrane
  - Using the predic8/membrane image
    - mounting
      - apis.yaml
      - conf/log4j.conf/yaml
  - Memory with Java in Docker
  - Image for minimal RAM usage
- When released:
  - Update OAuth2 sections in README.md
- Proxy Server Configuration Sample 
  - explains how to configure a proxy server
- Register JSON Schema for YAML at: https://www.schemastore.org TB
- create test asserting that connection reuse via proxy works TP
- Central description of MEMBRANE_* environment variables CG
  - Check https://www.membrane-api.io/gateway-documentation.html #configuration 
  - Like MEMBRANE_HOME...
  - @coderabbitai look through the code base for usages of these variables and suggest documentation
- API gateway best practice document TB - Start with conditions on the body (`if`, `choose`, API `test`) and media types:
    - Send the right Content-Type (`curl -d` sends form data); an empty body or one that is no XML/JSON at all is evaluated as an empty document, a broken XML/JSON body gives 400 (request) or 500 (response) whatever its Content-Type
    - Write fail-closed XPath guards: `not(/a = 'admin')` instead of `/a != 'admin'`. It is also true when `<a>` is missing, so a request without `<a>` counts as "not admin". `/a != 'admin'` is false then, which lets such a request slip past the guard
    - Check expected content-type at the beginning (Maybe an Interceptor like enforceContent)
- Add a streaming tutorial
  - Set retries: 0
  - Show that request.body is not available in the response

## Priority 2
- Add performance tutorial or tuning guide
  - forgetful exchange store
- Remove MemoryExchangeStore CG
  - It was used only by Membrane Monitor
- Tutorial: Replace httpbin and catfact TB
- Rate-limiting tutorial: rateLimiter behind a proxy or load balancer (X-Forwarded-For)
  - Next step in `distribution/tutorials/rate-limiting`, e.g. `50-Behind-a-Load-Balancer.yaml`: `trustForwardedFor` with `trustedProxyList` or `trustedProxyCount`, testable with `curl -H "X-Forwarded-For: ..."`
  - #3744 changed how `trustedProxyList` and `trustedProxyCount` are evaluated: both include the proxy that connects to Membrane, so the count is 1 for one load balancer
- Replace the deprecated Jedis API
  - Story: since the upgrade to Jedis 8.0.2, `JedisPool` and `JedisSentinelPool` (`RedisConnector`) and `Jedis.setex` (`RedisSessionManager`, `RedisOriginalExchangeStore`) are deprecated. They still work, but may be removed in a later major version.
  - Move to the client API Jedis recommends now (`RedisClient`, and `RedisSentinelClient` for sentinels; `set` with `SetParams.ex` instead of `setex`).
  - Keep the `redis` attributes as they are: `host`, `port`, `dbNumber`, `user`, `password`, `ssl`, `timeout`, `connectionNumber`, `minIdleConnection`, `useSentinels`, `masterName`.
  - Check the sentinel case: `getJedisWithDb()` authenticates sentinel connections by hand and calls `select(dbNumber)` on every borrowed connection; the new API may take both in the client configuration.
  - Test against a real Redis (plain, password, user + password, TLS, sentinel); the unit tests only use a map-backed fake.
- Remove the `-XX:-UseBASE64Intrinsics` workaround for CVE-2026-114938 ("Java4Shell") (#3814)
  - Story: #3814 turns off the Base64 intrinsics of the JVM, a mitigation for a memory corruption in the AVX-512 Base64 decoder of JDK 17, 21, 25 and 27 on x86-64. It costs Base64 performance on CPUs with AVX-512 and is not needed once the JDK is fixed (Oracle JDK 17.0.21.1, 21.0.13.1, 25.0.5.1, 27.0.1.1, Corretto 17.0.21.1.2, Temurin builds to follow).
  - When: the Docker images ship a fixed JDK (`eclipse-temurin:25-jdk` in `distribution/docker/Dockerfile`, `amazoncorretto-21` in `Dockerfile`), and fixed builds of all Java versions Membrane supports have been out long enough to be widely installed.
  - Undo #3814: the flag in `distribution/scripts/start_router.sh` and `start_router.cmd` (including their comments), the `java` arguments on the Windows service page of membrane-api.io (`src/deployment/windows-service/index.html`), and the `java` calls in `distribution/examples/security/oauth2/{github,google}/service-proxySSL.{sh,ps1}`.
  - Add a release note saying the flag was removed, and that operators on an unpatched JDK can keep it with `-XX:-UseBASE64Intrinsics` in `JAVA_OPTS`.
- Tutorial: production and security configuration in `distribution/tutorials/operation/` (#3526)
  - Story: there is no tutorial on how to configure Membrane for production. The removed examples `examples/configuration` and `examples/extending-membrane/configuration-properties` had parts of it (method validation, outbound proxy, offline sample, properties and environment variables, includes); these should end up here or in another tutorial.
  - Existing step: `operation/70-Production-Settings.yaml` covers `rateLimiter`, `jsonProtection`, a security header, Prometheus metrics and a health probe, and ends with a checklist. Decide whether to extend it or add a step next to it. Fix it either way:
    - It points to a repo-root `PRODUCTION.md` that does not exist.
    - Its number `70-` collides with `70-Record-Messages-In-Loki.yaml`.
  - Candidate content:
    - `configuration:` block:
      - `production: true`: less detail in error messages sent to clients
      - `hotDeploy: false`: no watching and reloading of the configuration file
      - `retryInit` / `retryInitInterval`: whether startup continues when an API fails to initialize (e.g. a WSDL that cannot be downloaded)
    - Exchange store: `forgetfulExchangeStore` instead of the default `limitedMemoryExchangeStore`, so bodies are not kept in memory (memory, sensitive data)
    - Request validation and hardening:
      - `methodValidator` (`uppercaseMethodValidator`, `knownMethodValidator`, `rfc9110MethodValidator`, `defaultMethodValidator`): `maxLength`, `allowTrace: false` → 501
      - Limit the size of requests and responses; transport limits (header and body sizes, timeouts)
      - `jsonProtection` before `openapi`: `maxKeyLength` (default 256) rejects long JSON body keys before `patternProperties` regexes run against them. This limits ReDoS but doesn't rule it out, and it does not cover query parameter, form or multipart field names; decide whether those need a limit too.
      - `..` in the `rewriter`
    - Configuration management:
      - Properties and environment variables (`${env.X}`), secrets not in the file
      - Splitting the configuration with includes
      - Outbound HTTP proxy (`httpClientConfig`)
    - Operations:
      - Admin console and admin API only on an internal interface, or turned off
      - Production `log4j2.xml`: `INFO` level, rotation, no secrets
      - JVM memory settings (`JAVA_OPTS`), running as non-root
  - Related: "API gateway best practice document" (Priority 1), "Make ForgetFulExchangeStore the default" (Membrane 8.0.0).

## Priority 3
- OpenAPI: validate `in: cookie` parameters
  - Path, query and header parameters are validated; cookie parameters currently are not.
- OpenAPI: support `style: matrix` path parameters (#3544)
  - Story: values like `/customers/;id=7` (array `;id=3,4,5` or `;id=3;id=4;id=5`, object `;id=role,admin` or `;role=admin`, empty `;id`) are not supported. The validator matches path templates against the routing path, which removes `;...` and merges the emptied segment, so such requests get a 404.
  - Idea: match a second path that keeps segments consisting only of `;...`, accept a captured `;...` value only for parameters the selected operation declares as `style: matrix`, and parse it per RFC 6570.
  - Security: return 400 if the routing path selects a different path item than this matrix-aware path. Otherwise `/customers/;x/orders` would be validated against `/customers/{id}/orders`, while a backend that merges slashes serves a literal `/customers/orders`.
  - Open: the style may differ per method of one path item; `;jsessionid` next to matrix values ends up in exploded objects with `additionalProperties`. The RFC 6570 form `/customers{id}` → `/customers;id=7` stays out of scope.
  - Related: `simple`-style array/object path parameters are not parsed either, `PathParametersValidator` validates the raw string.
- OpenAPI: support `unevaluatedItems` (JSON Schema 2020-12, OAS 3.1 and later)
  - Story: the keyword is never read, so arrays are validated as if it were absent. `unevaluatedItems: false` does not reject any items.
  - It applies to the items not evaluated by `prefixItems`, `items` or `contains`, including those of the `allOf`/`anyOf`/`oneOf`/`$ref` subschemas that validated successfully. `ObjectValidator` does the same for `unevaluatedProperties`.
  - Related: #3499 (`prefixItems`).
- OpenAPI: support `if`/`then`/`else` and `dependentSchemas` (JSON Schema 2020-12, OAS 3.1 and later) (#3481)
  - Story: `SchemaValidator.validateKeywords` handles `allOf`/`anyOf`/`oneOf`/`not`, but never reads `if`, `then`, `else` or `dependentSchemas`, so a schema that relies on them doesn't enforce them. With `if: {properties: {kind: {const: cat}}, required: [kind]}` and `then: {required: [lives], properties: {lives: {type: integer}}}`, both `{"kind": "cat"}` and `{"kind": "cat", "lives": "wrong"}` are accepted instead of getting a 400. `dependentSchemas: {creditCard: {required: [billingAddress]}}` is never checked either.
  - Idea, in `SchemaValidator.validateKeywords`:
    - `if`/`then`/`else`: validate against `if` without reporting its errors. If it is valid, validate against `then`, otherwise against `else`. A missing `then` or `else` accepts. Applies to every type, not only objects.
    - `dependentSchemas`: for each property the object has, validate the whole object against its subschema.
  - `ObjectValidator.collectEvaluatedProperties` already reads these keywords for `unevaluatedProperties` and counts a `then`/`else`/`dependentSchemas` subschema only if the object is valid against it. That stays as it is (the spec collects annotations only from valid subschemas), but today a `lives` with a wrong type is reported as *unevaluated* instead of "not an integer". Once the keywords are validated, the error names the real violation. Update the Javadoc there that says no other path validates them.
  - Related: `dependentRequired` is not validated either.
- WebServiceExplorerInterceptor
  - Support multiple services, ports, ...
  - Refactor
- JMXExporter:
  - Tutorial
  - Example
  - See JmxExporter
- upgrade to jackson 3
  - When OpenAPI Parser: swagger-parser-v3 is released with Jackson 3 support
- refactor JdbcUserDataProvider
- Discuss renaming the WebSocketInterceptor.flow to something else to avoid confusion with flowParser
- Migrate deprecated finally to try with resources
- YAML:
  - method: Suggest GET, POST, ...
  - openapi/rewrite/protocol provide http and https options
- Refactor: File-, JDBC-, LDAP- and StaticUserProvider
- Make the maximum HTTP line length configurable in YAML
  - Story: the limit for a single start line or header line (default 8092) can only be set with the JVM system property `membrane.core.http.body.maxlinelength`, e.g. through `JAVA_OPTS`. It is read once into static fields of `HttpUtil` and `Http2Logic` (HTTP/2 header decoder), so it is global, undocumented, and needs a restart to change. The name is misleading: it limits start and header lines, not the body.
  - Move it into the configuration, e.g. the transport configuration from #3315, and pass it down to `HttpUtil.readLine(InputStream, int)`, which takes the limit as a parameter once #3379 is merged.
  - Keep the system property as a fallback, or deprecate it.
  - Document that zero or less means no limit.
  - Related: #3382 (a line over the limit gets a connection reset instead of 414/431), #3378 item 3 (8092 is probably a typo for 8192).
- soapHeader interceptor
  - Story: add or remove SOAP header blocks by configuration. Replaces the removed `add-soap-header` example, which needed a custom Java interceptor.
  - Idea:
    ```yaml
    - soapHeader:
        remove:
          name: Security
          namespaceUri: http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd
        add:
          src: |
            <ns1:token xmlns:ns1="http://example.com/auth">${//token}</ns1:token>
          language: xpath
    ```
  - Parse with the hardened XML parser.
  - Use xmlConfig for Xpath. See how other interceptors use it.
- `rateLimiter`: shared store for the request counts, with a Redis implementation
  - Story: the counts live in memory in each instance (`LazyRateLimit`). With several Membrane instances behind a load balancer, every instance counts on its own, so a client gets the limit once per instance. Reloading the configuration resets the counts.
  - Idea: an interface for the store, with the in-memory store as the default and a Redis store that uses the existing `RedisConnector`, e.g. `INCR` plus `EXPIRE` per key and period.
  - `RateLimitStrategy` is an abstract class today; `countRequest(key)`, which returns the count together with the end of its period, is what a store has to provide.
  - To decide: per-key periods (Redis key expiry) instead of the one period for all keys that `LazyRateLimit` uses; what happens when Redis is unreachable (fail open or closed).
  - Related: "Replace the deprecated Jedis API" (Priority 2).
- ReplaceInterceptor: TB
  - allow also XPath
  - allow to use expressions for the replacement

## Membrane 8.0.0 (Java 25)

- Make ForgetFulExchangeStore the default 
  - LimitedMemoryExchangeStore is the default.
  - It stores every message in memory. And evicts older ones.
  - It is only used for the calls of the admin console
  - Maybe we could make so that it is only used when the admin console is configured. By program or by documentation.
- `adminConsole` and `adminApi`: option to mask sensitive data in the calls (`maskSensitive`)
  - Story: the details of a call show user name and password in the target URL (`targetUrl`) and in `destinations`, and the header fields (e.g. `Authorization`, `Cookie`) and the raw message unmasked. That helps to debug a failing authentication, but not everyone who can open the console should see credentials. #3931 (PR #3935) hides them only in the Target column and its filter.
  - Idea: an attribute named like the one on `log`:
    ```yaml
    - adminConsole:
        maskSensitive: true
    ```
    - `true`: mask user name and password in `targetUrl`, in `destinations` (call details and the node status table), the header fields and the raw message, with `SensitiveDataFilter` and `URLParamUtil`. Message bodies stay as they are.
    - `false`: show everything, as today.
  - The same for `adminApi`, which serves calls and their details as JSON (`/calls`, `/exchange/<id>`).
  - To decide: the default. `false` keeps today's behavior; `true` matches `log`, which masks by default, but is **breaking** for users who debug with the console.
- Remove `ExchangeStore.removeAllExchanges(AbstractExchange[])`
  - Story: nothing in Membrane calls it since #3353 removed the last caller, a test. All stores still implement it: `MemoryExchangeStore`, `LimitedMemoryExchangeStore`, `FileExchangeStore`, `MongoDBExchangeStore`, `ElasticSearchExchangeStore`, `LokiExchangeStore` and `ForgetfulExchangeStore`.
  - Remove it from the interface and from all stores. `removeAllExchanges(Proxy)` stays: `RuleManager.removeRule()` and `replaceRule()` use it.
  - **Breaking** for code outside Membrane that calls it, and for custom stores that implement it with `@Override`.
- Rename `Message.isBodyEmpty()` to `isKnownToBeEmpty()`
  - Story: `isBodyEmpty()` never reads the body. For an unread body that is chunked or ends with the connection it returns `false`, even if the body turns out to be empty, so `false` can also mean "not known yet". Code that reads the body anyway has to use `isEmptyOnceRead()`, but the name does not say so. `transform`, `validator` and `analyser` used the wrong one and failed on an empty body labelled as gzip (PR #4071).
  - Reading the body in `isBodyEmpty()` is not an option: `log` would hang on event streams, `emptyBody()` would load a body into memory only to drop it, and `openapi` and the body protection plugins inspect the body as a stream.
  - Check each caller for which of the two it needs. `soap2json`, `json2soap`, `xml2json` with a schema, `kubernetesValidation` and `echo` read the body after the check.
  - **Breaking** for code outside Membrane and for scripts that call `isBodyEmpty()` or use `bodyEmpty`.
- Remove `maxDays` from `fileExchangeStore`
  - Story: `maxDays` is documented to delete exchange folders older than the given number of days, but it has never worked when set in a configuration:
    - From 4.1.0, where it was added, nothing called `initializeTimer()`, the method that schedules the cleanup.
    - Since 7.0.0 (#2068) the constructor calls it. The configuration sets `maxDays` only after the constructor has run, so `initializeTimer()` still sees the default `-1` and schedules nothing.

    The exchange directory grows without limit, whatever `maxDays` says.
  - Making it work, as PR #3867 does for #3826, takes lifecycle code in the gateway: a daily timer task, a worker thread so that deleting many files does not hold up the router's shared timer (health checks, idle connections, JWKS refreshes), and waiting for a running cleanup on stop and reload, so that a replaced store does not keep deleting with its old `maxDays`.
  - Idea: remove the attribute and the cleanup instead. Deleting old files is the job of the operating system or the platform, not of the gateway: a cron job, e.g. `find logs -mindepth 3 -maxdepth 3 -type d -mtime +30 -exec rm -rf {} +` for the `<year>/<month>/<day>` folders, `logrotate`, a Kubernetes CronJob, or a volume with a retention policy. That keeps the gateway simple.
  - Name the alternative in the `fileExchangeStore` reference docs and in the release notes.
  - **Breaking**: configurations that set `maxDays` fail at startup. No behavior is lost, as the attribute never had an effect.
  - Related: if this is decided, close #3826 and PR #3867.
- Remove Interceptors:
  - StatisticsCSVInterceptor, StatisticsJDBCInterceptor: They are obsolete; use Prometheus metrics or the access log instead.
  - CacheInterceptor (`cache`, with `inMemoryStore` and `fileStore`): deprecated in 7.x. It is no valid HTTP cache.
    - Alternatives: an HTTP cache in front of or behind Membrane (Varnish, nginx, a CDN), or a package or registry mirror (apt-cacher-ng, a Docker registry mirror).
    - Remove `CacheInterceptor`, `Node`, `PositiveNode`, `NegativeNode` and `CacheInterceptorTest`. `URIUtil.toLocalPath` stays (`login` uses it); drop `cache` from the location notes ("One form for resource locations").
    - **Breaking**: configurations that contain `cache` fail at startup. Add a migration-guide entry.
- change all maven packages to membrane-api.io
  - Needs changes at maven central
- global:
  - global runs between client and Membrane. We need a global also between Membrane and the backend.
  - Ideas: 
    - global/inbound global/outbound
      - keep global to be backward compatible?
    - globalInbound
    - globalOutbound
- Remove deprecated finalize blocks
  - Remove `Header.getContentEncoding()` (deprecated in #3819): it reads only the first `Content-Encoding` field line. Callers, including scripts, use `getContentCodings()`.
- Remove XML configuration
- Remove WAR support (the `war` module)
  - Story: the `war` module packages Membrane for a servlet container (Tomcat, Jetty): `MembraneServlet` with `ServletTransport`, `MembraneServletContextListener`, and `FileSchemaWebAppResolver`, which reads locations through `ServletContext.getResourceAsStream`.
  - It loads its configuration only as `proxies.xml` through Spring's `XmlWebApplicationContext` (`proxiesXml` init parameter), so it stops working with the removal of the XML configuration anyway, unless it is ported to YAML.
  - It has its own resolver, transport and Jetty integration tests (`ServletIntegrationTests`), which have to follow every change to locations, resolvers and the HTTP handling, e.g. #3907 (PR #3940).
  - Alternatives: the standalone distribution, the Docker image, or embedding `core` in an application.
  - Remove the module from the root `pom.xml`, the `war` directory, the servlet dependencies only it uses, and the step for `service-proxy-war` in the comment of `NamespaceHandler`. Check the release workflow and Maven Central publishing for the `service-proxy-war` artifact.
  - **Breaking**: deployments in a servlet container have to move to the standalone gateway or Docker.
- Remove the XML-only deprecation mechanism `excludeFromJson` from `@MCAttribute` and `@MCChildElement`
  - Story: `excludeFromJson = true` keeps a deprecated attribute or child element in the XSD, but hides it from the JSON Schema and from the YAML parser (`McYamlIntrospector`). The only user is `return`'s `statusCode`, the deprecated alias for `status` (`ReturnInterceptor.setStatusCode`). Once the XML configuration is gone, the mechanism has nothing left to do.
  - Remove `setStatusCode`/`getStatusCode`, then the annotation attribute and everything that reads it: `AttributeInfo.excludedFromJsonSchema()`, `ChildElementInfo.excludedFromJsonSchema()`, the filters in `JsonSchemaGenerator` and `McYamlIntrospector`, the `excludeFromJson` attribute written by `HelpReference` (check whether the membrane-api.io doc generator reads it), `HelpReferenceTest` and the two rows in `docs/DEVELOPING.md`.
  - Not breaking on its own: YAML never accepted `statusCode`.
  - Related: `@MCElement(mixed = true)` only switches on mixed content in the XSD and has to match `@MCTextContent`. Without XML it can be derived from `@MCTextContent`.
- configure log4j with YAML
- Remove SOAP2REST XSLT Interceptor (?):
  - rm HTTP2XMLInterceptor
  - rm com.predic8.membrane.core.http.xml
- Remove `AbstractXmlElement` and `XMLElement` (`com.predic8.membrane.core.config`)
  - Story: `AbstractXmlElement` is the hand-written StAX parser and writer of the old configuration (`parse`, `write`, `toXml`, `parseAttributes`, `getElementName`). Today the configuration is read with the annotations (`@MCElement`, `@MCAttribute`, ...), for XML and for YAML. 29 classes still extend it, directly or indirectly, 13 of them without using it.
  - Unused, remove `extends AbstractXmlElement` and the overridden methods. `core` and its tests compile without them:
    - `interceptor.balancer`: `ByThreadStrategy`, `RoundRobinStrategy`, `PriorityStrategy`, `faultmonitoring.FaultMonitoringStrategy`, `Node`, `JSESSIONIDExtractor`, `XMLElementSessionIdExtractor`, `PolyglotSessionIdExtractor`
    - `interceptor.authentication.session`: `SessionManager` (with its subclass `JwtSessionManager`), `AccountBlocker`
    - `interceptor.formvalidation`: `FormValidationInterceptor.Field`
    - `interceptor.rest`: `REST2SOAPInterceptor.Mapping`
  - Still used, all in `com.predic8.membrane.core.http.xml`: `Component`, `Exchange`, `Header`, `Headers`, `Host`, `JSONBody`, `Message` (with `Request` and `Response`), `Param`, `Path`, `PlainBody`, `Port`, `Query`, `URI`, `XMLBody`. They describe an HTTP message as XML for `http2xml`, `rest2Soap` and `soap2Rest`.
  - The two base types can go once the `http.xml` package is removed (see "Remove SOAP2REST XSLT Interceptor") or no longer needs them. Removing `http2xml` and `soap2Rest` is not enough, as `rest2Soap` uses the package too.
  - **Breaking** only for code outside Membrane that calls these methods or extends the base class. The configuration does not change.
- Log harmonization:
  - Decide if log message start with uppercase or lowercase.
     - e.g.:  Error loading log configuration., Started 1 API:, Closing server port:, listening at '*:2000'
- Remove AuthHead2BodyInterceptor (`authHead2Body`)
  - Customer-specific (hard-coded namespaces) and effectively dead: it only overrides `handleRequest(AbstractExchange)`, which the pipeline never calls
- Remove proxies.inactive.xml from conf Folder
  - Also README.md in conf
- Upgrade baseline to Java 25
  - Bump `javac.source`/`javac.target` from 21 to 25 in the root pom.xml
  - Simplify `Util.createNewThreadPool()`: the reflective lookup of `Executors.newVirtualThreadPerTaskExecutor` and the `--enable-preview` handling are leftovers from the Java 19/20 preview era; call it directly and drop the `-Dmembrane.virtualthreads` fallback (or keep the flag as a plain if).
- Evaluate: virtual threads for HTTP/1 client connections
  - Story: HTTP/2 (`Http2ServerHandler`, `Http2Client`) already runs on virtual threads via `Util.createNewThreadPool()`. HTTP/1 connections still go through the `ThreadPoolExecutor` in `HttpTransport` (platform threads, core 20, unbounded max). On Java 21 this was left alone deliberately: a virtual thread blocking inside a `synchronized` block pins its carrier thread, which is risky for connection handling under load. JEP 491 (Java 24) removed monitor pinning, so with a Java 25 baseline that argument is gone.
  - Check whether switching `HttpTransport` to a virtual-thread-per-task executor makes sense. If yes, account for what the pool currently provides:
    - Backpressure: `maxThreadPoolSize` is a documented attribute and `HttpEndpointListener` handles `RejectedExecutionException` by closing the socket. A per-task executor never rejects — replace with a `Semaphore` or rely on `concurrentConnectionLimitPerIp`. Dropping the attribute is a breaking change.
    - `coreThreadPoolSize`: meaningless without a pool (virtual threads are not pooled). Deprecate/ignore it with a warning; removing it is a breaking change.
    - Thread naming: keep "router" thread names via `Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("router-", 0).factory())`.
    - Graceful shutdown / hot deploy: `shutdown()` + `awaitTermination()` in `closeAll()` works unchanged with a per-task executor.
- Read HTTP start lines and header lines in bulk (`HttpUtil.readLine`) (Is it worth it?)
  - Story: `readLine` calls `read()` once per byte, and every call takes the stream's lock. Reading ahead into an array and scanning it took 23–28 instead of 93–294 ns per line in a JDK 25 micro-benchmark, and saved about 1.8 µs of gateway user CPU per request in the Azure fullproxy test; throughput stayed within noise (measured on an earlier variant of PR #3379).
  - Parked for 8.0: so it never blocks where the byte-by-byte loop would not, the bulk read has to know how many bytes the `BufferedInputStream` holds, which needs a subclass. On Java 21–23 a subclass locks with `synchronized`, so an HTTP/2 virtual thread that reads a backend response pins its carrier thread; with as many slow backend reads as CPU cores, every virtual thread stalls. JEP 491 (Java 24) removed monitor pinning.
  - Do it after the line-parsing fixes in #3378, so the bulk path follows the corrected terminator rules instead of mirroring each fix.
  - Design: let the connection stream scan its own buffer for the terminator instead of mark/reset/skip. That also avoids leaving a mark pending after the headers, which makes the first body reads refill in small pieces.
  - Starting point: branch `perf/http-util-readline-bulk-read` (implementation, comparison tests across stream types, packet/stall sweep with a misreported `available()`).
- `RuleManager.addProxy`/`addProxyAndOpenPortIfNew`: drop the unused `RuleDefinitionSource source` parameter
  - Story: `source` (`SPRING` vs `MANUAL`) is threaded through both methods and ~10 call sites across `main` and `test` but never read anywhere in `RuleManager` — no field stores it, no branch or log line depends on it. Either wire it into an actual behavior/log distinction, or remove the parameter and the `RuleDefinitionSource` enum from all callers in one cleanup pass.
- `xmlProtection` and `jsonProtection`: inspect responses, not only requests
  - Story: both plugins pin themselves to the request flow in their constructors (`setAppliedFlow(REQUEST_FLOW)`), so a backend answering with a malicious or oversized document is never inspected. A gateway that shields the backend from the client should be able to shield the client from the backend as well.
  - This matters most for an outgoing proxy: there the party to protect is the internal client, and the untrusted document arrives in the *response* from some server on the internet.
  - **Breaking**: letting the flow be chosen means the plugin has to be placed explicitly in a `request:` or `response:` block instead of being written directly into `flow:`, where it silently means "request only" today.
  - Rename clamav interceptor to virusscanner and make clamav just one option even there is no other scanner at that time.
    - flow/virusscanner/clamav: {}

      Old:
      ```yaml
      flow:
        - xmlProtection: {}
      ```
      New:
      ```yaml
      flow:
        - request:
            - xmlProtection: {}
        - response:
            - xmlProtection: {}
      ```
  - To decide: whether a violation found in a response maps to a gateway error (502) rather than the 400 a request violation gets, since the fault is the backend's and the detail must not leak to the client.
- Harmonize the outcome of security interceptors on rejection: `RETURN` or `ABORT`
  - Story: security interceptors end the flow differently when they reject a message. `RETURN` runs the response flow of the interceptors already passed, `ABORT` calls their `handleAbort()` instead. Which one happens depends on the plugin, not on the kind of rejection:
    - `RETURN`: `apiKey`, `jwtAuth`, `rateLimiter`, `clamav` (even when the scanner can't be reached), `tokenValidator` (invalid token)
    - `ABORT`: `basicAuthentication`, `accessControl`, `jsonProtection`, `xmlProtection`, `sqlInjectionProtection`, `mcpProtection`, `jsonRPCProtection`, `wsSecurity`, `validator`
  - Effect: replacing `apiKey` with `basicAuthentication` changes what happens to the 401. With `ABORT`, the plugins before it no longer process the response, unless they handle `ABORT` themselves like `cors`: a `setHeader` in a `response:` block is skipped. Plugins in an `abort:` block run only with `ABORT`.
  - For 8.0: scan all interceptors for the outcome they return on rejections and on errors, in the request and in the response flow. Then define one rule for security interceptors, document it in the Javadoc of `Interceptor` and `Outcome`, and change those that deviate.
  - To decide:
    - `RETURN` or `ABORT` for a rejection (missing or wrong credentials, limit exceeded, harmful content). The Javadoc of `Interceptor` leaves it open: `RETURN` is for a regular result, `ABORT` for a message the response flow can't do anything useful with.
    - Whether internal errors (scanner or authorization server not reachable) always give `ABORT`.
  - Test the outcome of each security interceptor, so that new ones follow the rule.
  - **Breaking**: for the plugins that change, `response:` and `abort:` blocks run in other cases than today. Name the plugins in the release notes.
- Scripting `cookie`/`cookies` map (`LazyCookieMap`) read-only
  - for Groovy
  - Story: `put`/`remove`/`clear`/`putAll` (and `keySet`/`entrySet`/`values` views) change a private copy and are silently dropped. The parsed map is also cached, so it goes stale after `header.put('Cookie', …)`.
  - Fix: mutators throw `UnsupportedOperationException` pointing to `header.put('Cookie', …)`; re-parse on every access (live like `SpELCookie`).
  - **Breaking**: scripts calling `cookie.put(...)` fail instead of silently doing nothing.
  - Related: in the response flow `cookie` is always empty (it only parses `Cookie`, not `Set-Cookie`). Document or address separately.
  - What about setting cookies?
- Teardown lifecycle for interceptors when the context reloads
  - Story: `Interceptor` only has `init()`. Anything an interceptor starts, e.g. the Kafka producer from `KafkaProducerInterceptor`, is only stopped through a `@PreDestroy` method, and it is not confirmed that the bean registry calls it for an interceptor nested in an API's flow. On a hot deploy or reload the old interceptor instances may keep running, so connections would be left open.
  - Check whether there is a teardown lifecycle for interceptors when the context reloads (`DefaultRouter.stopRuntimeForReload`, `closeRegistryIfSupported`). If not, add one, e.g. a `destroy()` on `Interceptor` that the router calls on stop and on reload.
  - Related: a start hook after all APIs are initialized. `KafkaConsumerProxy` starts the consumer from `init()`, before the interceptors of its flow are initialized, so the Kafka extension has to wait itself until the router is running.
- Lifecycle for APIs: stop an API when it is removed or replaced
  - Story: `Proxy` only has `init()`. `@PreDestroy` runs only when the bean registry is closed (`BeanRegistryImplementation.close()`, on router stop or reload). Deleting or changing an API by hot deployment (`DefaultRouter.handleBeanEvent`), in the Admin Console, over JMX, or replacing it with a clone in `RuleReinitializer` (retryInit) goes through `RuleManager.removeRule()`/`replaceRule()`, which never stop the old instance. The registry keeps the old bean's callback until shutdown.
  - Affected: `kafkaConsumer` (`KafkaConsumerProxy`) and `jmsConsumer` (`JmsConsumerProxy`). A removed or replaced consumer keeps receiving messages and delivering them to its old target until Membrane stops. Hot deployment of a changed `apis.yaml` is not affected: it reloads the whole configuration and closes the bean registry, which stops the old consumers. Affected are changes from the Kubernetes watcher, the Admin Console and JMX.
  - Also `kafkaConsumer` with retryInit: the consumer starts in `init()`, before the interceptors of the flow. If one of them fails, the API stays inactive with a running consumer that reads without delivering. Every retry replaces the API with a clone, and `clone()` and `replaceRule()` both initialize it, so the consumer is restarted twice per retry and the consumer group rebalances. Also, without the Kafka extension Membrane starts anyway with an inactive API, although the docs say it does not start. For now `kafkaConsumer` refuses to start when retryInit is on, but `AbstractProxy.init` swallows that exception under retryInit, so Membrane starts anyway with the API inactive and retries it forever.
  - Idea: `Proxy.destroy()`, called by `RuleManager.removeRule()` and by `replaceRule()` on the old API **before** `newProxy.init()`. A clone shares the consumer reference with the original, so stopping the old API after the clone was initialized would stop the clone's consumer. Stopping first also keeps two consumers of the same group from running at once.
  - Then look at `kafkaConsumer` again: drop the shared `AtomicReference` that clones need for `@PreDestroy`, allow retryInit again, and check what happens when `newProxy.init()` fails after the old consumer was stopped.
- `groovy`: serialize a returned `List` to a JSON body like a `Map`
  - Story: since 7.9 the `javascript` plugin turns a returned array into a JSON body (`isListSerializedToJson()` in `AbstractScriptInterceptor`). `groovy` still ignores a returned `List`, so the two languages differ.
  - **Breaking**: `list.each {...}`, `collect` or `findAll` as the last statement returns a list, which then replaces the body. Name ending the script with `CONTINUE` in the release notes. Then remove the hook.
- `template`: render `.xml` template files with the streaming engine and escape inserted values
  - Story: a `template` whose `location` ends in `.xml` is rendered by Groovy's `XmlTemplateEngine`, which escapes only the template's own text. Values inserted with `${}`, also in attributes, and with `<gsp:expression>` are not escaped. All other templates use the adapted `StreamingTemplateEngine`, which escapes `${}` and `<%= %>` for the content type.
  - Fix: drop `XmlTemplateEngine`. A `.xml` file only sets the content type to `application/xml` (as `.json` does for JSON) and is rendered by `StreamingTemplateEngine` with XML escaping. The output is no longer re-indented (`pretty: true` formats it). Check whether the built-in functions (`xpath()`, `user()`, ...) work in `.xml` files today; only the streaming engine sets the `fn` delegate.
  - Raw XML stays possible as with inline templates: `<% out << x %>`, or a DOM node or node list, e.g. from `xpath()`.
  - **Breaking**: `<gsp:scriptlet>` and `<gsp:expression>` are no longer processed. If a template declares the `http://groovy.codehaus.org/2005/gsp` namespace, fail at startup with a `ConfigurationException` that shows the rewrite (`<gsp:scriptlet>` → `<% %>`, `<gsp:expression>` → `${}`), so it is never output literally. Values that inserted markup through `${}` are escaped now. Comments are no longer removed.
  - Until then, the `template` reference docs say that values in `.xml` files are not escaped.
- Reorganisation of *Util* classes. Check for duplicates and right place.
- WSDL validation: change the default of the `validator` attribute `headers` from `none` to `bound`
  - Story: 7.8 can validate SOAP header blocks (#3582) but leaves it off by default, so an update does not start rejecting messages whose headers passed before. With `bound`, the header blocks the WSDL binds with `soap:header` and `soap:headerfault` are validated against the WSDL's schemas.
  - **Breaking**: a message with an invalid bound header block is rejected. Name `headers: none` in the release notes as the way to keep the old behavior.
  - Change the default of the `headers` field and `@default` of `setHeaders` in `ValidatorInterceptor`, and of the `WSDLValidator` constructors without a `HeaderValidation` parameter.
- OpenAPI: map the matched base path to the base path of the backend server
  - Story: the `servers` of an OpenAPI are alternatives for the same API, so with `/public` and `https://backend.example/v1`, `/public/pets` and `https://backend.example/v1/pets` are the same operation. An `api` without a `target` accepts requests under the base path of every server, but `OpenAPIInterceptor.setDestinationsFromOpenAPI` takes only scheme, host and port from the server URL and appends the request URI unchanged. With #4098, `/public/pets` is forwarded to `https://backend.example/public/pets`; before, the relative URL made every request fail with 500. Forwarding is only right if the matched base path is also that of the backend.
  - Affected:
    - relative and absolute servers with different paths, as above
    - several absolute servers with different paths: with `https://a.example/v1` and `https://b.example/v2`, a request to `/v1/pets` can go to `https://b.example/v1/pets`
    - `rewrite.basePath`: with `/boutique` for `http://localhost:3000/store`, the backend gets `/boutique/products`
  - The validator knows only one base path, that of the first server or `rewrite.basePath` (`@TODO` in `OpenAPIValidator.init`). With validation, requests under the base path of any other server usually get a 404. If the base paths overlap, they can be validated against the wrong operation: with the servers `/v1` and `/v1/v2` and the paths `/pets` and `/v2/pets`, a request to `/v1/v2/pets` is matched by the base path `/v1/v2`, but validated against `/v2/pets` instead of `/pets`.
  - Idea: `handleRequest` already determines the matched base path. Replace it with the path of each absolute server when building the destinations, and match the paths of the OpenAPI relative to the matched base path in the validator.
  - Security: base paths are matched in routing form (`toRoutingPath`), but the raw URI is forwarded. Cutting the prefix off the raw URI by length is wrong for `//public/pets`, `/public;x=1/pets` or encoded characters. The path that is validated and the path the backend gets must select the same operation. Keep the query string and the encoding of the remaining path.
  - To decide: whether `rewrite.basePath` maps back to the path of the server URL as well, or keeps forwarding the rewritten path.
  - Tests: different base paths for relative + absolute and for several absolute servers, in both orders, with and without validation; overlapping base paths; `rewrite.basePath`; the URI forms above.
  - **Breaking**: backends that expect the incoming base path get the one from the server URL. For `rewrite.basePath`, today's behavior is documented in `tutorials/openapi/40-Explicit-Rewrite.apis.yaml`, which has to change with it.
  - Related: "Resolve the backend URL (destination) late", #4099 (server URL without a leading slash).
- OpenAPI: do not take the SNI of backend connections from the OpenAPI
  - Story: for an `api` without a `target`, `OpenAPIInterceptor` sets the host of the OpenAPI servers as SNI for the TLS handshake (`SNI_SERVER_NAME`). If the flow then chooses another backend, e.g. with `destination` or `balancer`, that name stays: with the server `https://a.example` and a `destination` to `https://c.example`, the handshake with `c.example` asks for `a.example`. The backend may answer with the wrong certificate or refuse the connection.
  - #4101 fixes the case of servers on different hosts and keeps a configured `serverName`. A single host is kept as SNI on purpose until 8.0, see **Breaking**.
  - Remove `OpenAPIInterceptor.setServerNameForSNI`. Without the property, `StaticSSLContext.applySNI` takes the host of the connection, and sends no SNI for IP addresses.
  - **Breaking**: a flow that calls the backend by IP address, e.g. `destination` to `https://10.0.0.5`, fails with 500 if the certificate is only valid for the host in the OpenAPI. Java accepts a certificate for the SNI or for the host of the connection, so the name from the OpenAPI makes that work today. The same applies to an internal host name that is not in the certificate. Such an `api` has to name the host, which already works in 7.x:
    ```yaml
    target:
      ssl:
        serverName: api.example.com
    ```
  - Test the destination with another host name, with an IP address, and with `serverName`.
- To discuss: make the regex engine a swappable component, with RE2/J or a comparable linear-time engine as the default
  - Story: configured regular expressions run on `java.util.regex`, which backtracks. Overlapping quantifiers can take quadratic or worse time on crafted requests (ReDoS). Today the operator has to avoid such patterns, see https://www.membrane-api.io/security/membrane-redos-protection.html.
  - A linear-time engine such as RE2/J (`com.google.re2j`, 114 KB, no dependencies) rules this out whatever the pattern.
  - Affected: every place a configured or spec-supplied pattern meets request data, e.g. `path` with `isRegExp`, `rewriter`, `regExReplacer`, `formValidation`, `rest2Soap` mappings, OpenAPI `pattern` and `patternProperties`, host matching.
  - Idea: one engine abstraction (compile, find, matches, replace with groups) used by all of them, selected globally in the configuration (e.g. `re2` default, `java` opt-in), maybe overridable per element.
  - **Breaking**: RE2 has no lookarounds, backreferences or possessive quantifiers. Configurations using them fail at startup with RE2 and need the `java` engine. Replacement syntax (`$1`) and flags (`(?i)`, Unicode case folding) differ in details.
  - To decide: whether an invalid pattern under RE2 fails at startup or falls back to `java` with a warning; how OpenAPI/JSON Schema `pattern` (ECMA-262) maps onto the engines; the performance of RE2/J for short inputs compared with `java.util.regex`.
- To discuss: make name, id and key of proxies simple and consistent
  - Story: a proxy has three ways to be told apart, and each place picks its own mix:
    - `key`: host, port, method, path and `test`. Used for routing. `APIProxy` only completes it in `init()`. Proxies with the same key are all kept at startup (with a warning), but one added at runtime is dropped.
    - `id`: optional and configured. Unique and restricted to `[A-Za-z0-9._~-]` since #3871. Used by `internal://`, the admin console, the admin API and the `apis.json` catalog.
    - `name`: for display. Taken from `name`, the OpenAPI title, the WSDL service or the Kafka/JMS topic or queue, else the id, else generated from the key. Shown in logs, the Prometheus `rule` label and traces, and used as a fallback reference.
  - Problems: every lookup needs a fallback for proxies without id, and each fallback differs:
    - the admin console uses `name:port`, `name:*` without port, and the `name:port` of proxies with id for links from stored exchanges (#3868 adds `name:port#n`);
    - `internal://`, resources and the admin API use id, then name (`getRuleByIdOrName`);
    - the catalog uses a slug of the key.

    Two proxies without id that share name and port can't be told apart. Persistent exchange stores keep only name and port (`FakeProxy`), so their links can't find a proxy by id.
  - Idea: every proxy always has an id, generated from the key when none is configured. The id is used for every reference, the name only for display, the key only for routing. Then remove the fallbacks.
  - To decide:
    - How generated ids stay stable: changing host, port or path changes them, and a `-2` suffix for collisions depends on config order.
    - Whether `getName()` falls back to a generated id or only to a configured one, so that logs and metrics keep today's names.
    - When the id is generated: after `init()`, before the proxy is registered, also for proxies added at runtime (admin console, Kubernetes). What happens when a configured id added later equals a generated one.
    - Storing the id in persistent exchange stores, so that the `name:port` alias can go.
    - Whether runtime and startup handle duplicate keys the same way (keep both, or reject).
    - Admin API route `/apis/<id>` (#3922).
  - **Breaking**: admin console URLs, `internal://` references by name, and catalog ids of proxies without id change.
- To discuss: remove `authentication` from the global `httpClientConfig`
  - Story: `authentication` under `configuration: httpClientConfig:` sets HTTP Basic credentials on every outgoing request of the clients that fall back to the global configuration: the target of every API, and `call`, `shadowing` and `oauth2Client` without a local `httpClientConfig` (`HttpClient.setAuthorizationHeader`, called on every attempt). It is only reasonable when every outgoing call uses the same identity, e.g. a gateway in front of a single backend.
  - Why it is a poor fit:
    - **The credentials go to every host.** Besides the target of every API, `call` and `shadowing` without a local `httpClientConfig` and the token requests of `oauth2Client` use the global configuration. Adding a third-party API, a shadow target or an OAuth2 token endpoint later sends them the backend password without any warning.
    - **It overwrites every other `Authorization` header.** `Header.setAuthorization` replaces the field. A client's own credentials, a `Bearer` token set by `oauth2Client`, or a header set in the flow never reach the backend. `oauth2Client` cannot be used together with it at all: the token request gets the global credentials instead of the client's (with `clientAuthentication: client_secret_post` from PR #3905, it sends both methods), and the backend request loses its token.
    - **There are scoped alternatives.** Setting the `Authorization` header in the API's request flow (e.g. with `setHeader`) sends the credentials to that API's backend, and to any later `call` or `shadowing` step that has no `authentication` of its own. Set it after those steps. `call` and `shadowing` accept a local `httpClientConfig` with `authentication`.
  - Idea: reject `authentication` in the global `httpClientConfig` (and in the transport's `httpClient`, which also applies to every API) with a `ConfigurationException` that names the alternatives. Keep it in the local `httpClientConfig` of `call` and `shadowing`.
  - To decide: whether targets need a way to set Basic credentials without writing the header by hand.
  - **Breaking**: configurations that rely on global Basic credentials have to set them per API.
- To discuss: one form for resource locations (#3907)
  - Story: `ResolverMap.combine(base, child)` returns a location in one of three forms, depending on the base location:
    - an absolute POSIX path with its escapes kept (`/opt/membrane/conf/cache%2Dv1`)
    - a literal canonical path for a relative base location and for every Windows path (`C:\membrane\conf\cache%2Dv1`)
    - a `file:` URI for a `file:` base location, e.g. `membrane.sh -c file:/...` or an embedded router (`file:/opt/membrane/conf/cache%2Dv1`)

    The resolvers decode every form once, so most callers don't notice. But the same string means different things: `%2D` is an escape in the first form and literal text in the second, and nothing in the string tells them apart. A child is a URI reference for an absolute POSIX, `http:` or `classpath:` base, and a literal path for a relative or Windows base. Callers that use the string itself see different values for the same configuration depending on OS and startup: XSD/WSDL system IDs (`AbstractIncludeImport`, `XmlSchemaMapping`), the base URI for JSON Schema `$ref`s, WSDL path rewriting (`SOAPProxy`, `WSDLPublisherInterceptor`), the `webServer` docBase check, and error messages. `URIUtil.toLocalPath` papers over this for the callers that need a file (`cache`, `login`), but a literal `%` in a directory name still breaks in the `file:` branch, which decodes the parent and re-encodes only spaces.
  - Idea: a location is always an absolute, encoded URI (`file:///opt/...`, `file:///C:/...`, `classpath:/...`, `http://...`).
    - `combine()` converts a literal base path with `Path.toUri()` (so a `%` in it becomes `%25`) and resolves a relative child against it as a URI reference, accepting a space and `\` as written.
    - Every resolver decodes once with `URIUtil.decodePath`. Filesystem callers use `Path.of(URI)`, which replaces the hand-written drive-letter and `localhost` handling in `URIUtil`.
  - To decide:
    - Is a relative child in the configuration a URI reference, where `%` must be written as `%25`, or a literal path? XSD/WSDL imports are URI references by spec.
    - How error and log messages show locations: as URIs, or converted back to local paths.
    - Which callers rely on the current string forms, e.g. as keys or prefixes. `ResolverMapCombineTest` pins all three forms; the Windows cases need Windows CI.
  - **Breaking**: `combine()` returns a `file:` URI for a relative or Windows base location, where it returns a literal path today. Callers that use the string itself (XSD/WSDL system IDs, `$ref` base URIs, error messages, string keys) see `file:///…` with `%` escapes instead. Files opened through the resolvers are not affected: the resolvers already decode every form once.
- To discuss:
  - validator/ValidatorInterceptor is for WSDL, XSD, Schematron, JSON Schema?
  - Maybe we should split that to wsdlValidator, xmlSchemaValidator, jsonSchemaValidator?
  - It might be confusing to have a wsdl or boundHeader property visible when JSON Schema validation is needed.

### Refactorings for v8

#### Build one immutable WSDL binding-validation model

Refactor WSDL validation metadata extraction into one immutable model built during validator initialization.

Relevant classes:
- WSDLMessageElementExtractor
- WSDLValidator
- BindingOperationMessage
- SoapBody
- SoapHeader

Body selection, possible headers, required headers, and fault headers currently perform overlapping traversals of services, bindings, operations, and schemas. Consolidate that work while retaining enough per-binding information to derive each validation rule correctly.

Requirements:
- Resolve the selected services, bindings, operations, message directions, and parts once.
- Discover global schema elements once, retaining cycle protection for schema imports.
- Represent empty bodies explicitly.
- Preserve documented service-wide header selection and required-header intersections across alternative bindings.
- Preserve SOAP version handling, RPC behavior, fault handling, abstract-WSDL behavior, configuration defaults, and existing warning behavior.
- Derive runtime lookup sets/maps from the model rather than repeating extraction logic.
- Use immutable collections after initialization.

Correct the known WSDL 1.1 §3.5 discrepancy during this refactoring:
- Absent soap:body/@parts includes all message parts; header binding does not subtract a part.
- parts="" selects no body parts.
- Explicit parts selects the named parts, including a part also bound as a header.
  Update header-only fixtures to specify parts="" where appropriate.

Add regression tests before changing the incorrect behavior. Cover absent/empty/explicit parts, shared body/header parts, different bindings of the same message, required-header intersections, faults, and cyclic schema imports.

Avoid expanding unrelated unsupported WSDL features. Use the repository’s targeted test workflow. Do not commit or push. Report the model, compatibility implications, and test results.

#### Harmonize JSON parsers

- Story: JSON is parsed in many places with differently configured parsers. About 76 classes in `core` create their own `new ObjectMapper()`, mostly with Jackson's lenient defaults, e.g. trailing tokens are ignored. The JSON Schema, OpenAPI and JSON-RPC validators already reject trailing data; other parsers do not.
- Central, immutable parser configuration in `JsonUtil` (shared `ObjectReader`s instead of mutable `ObjectMapper`s): strict by default (`FAIL_ON_TRAILING_TOKENS`, duplicate key detection), with one place for limits such as nesting depth and string length.
- Every validator and every interceptor that parses a body uses it. Parse the body once and keep the `JsonNode` on the message (see JSONBody under Improvements).
- **Breaking**: bodies that were accepted before, e.g. with trailing data or duplicate keys, are rejected.

#### Get rid of old JSON parsers

- `org.json` (`JsonToXml`, `Xml2JsonInterceptor`, `ElasticSearchExchangeStore`): replace with Jackson. Check that `xml2json`/`json2xml` output stays the same, or name the differences in the release notes.
- `json-smart`: only there for `json-path`. Configure `json-path` with the Jackson provider and drop the direct dependency if possible.
- Combine with the Jackson 3 upgrade.

#### Share field validation between urlencoded and multipart form bodies

- Story: `FormUrlEncodedValidator` and `MultipartFormDataValidator` both map named fields onto an object schema, but each implements that logic itself: matching `properties`/`patternProperties`/`additionalProperties`, `required`, choosing a decoding schema when several schemas or types apply, building arrays from repeated fields (`items`/`prefixItems`, `minItems`/`maxItems`), and validating the whole value.
- The copies have drifted apart: only the urlencoded `decodingSchema` treats `number` and `integer` as compatible. Multipart validates each part first and then decodes it a second time in `reconstructPart` to check whole-array keywords (`uniqueItems`, `contains`). Whenever the two decoding paths disagree, the rebuilt array is dropped and those keywords are silently skipped, e.g. `items: {type: [array, string]}` with plain-string parts gets past `uniqueItems`.
- Idea: one shared field validator over `name → List<raw value>`, with a decoder for each format:
  - urlencoded: percent-decoded text → scalar or JSON
  - multipart: bytes + effective content type → JSON, XML, binary, `text/plain` (incl. base64 `Content-Transfer-Encoding`). The decoder reports parse errors per part, e.g. "Part 'x' could not be parsed as XML".
  - Each value is decoded once and the result is validated once, so `reconstructPart` goes away.
- Out of scope: query parameters (`QueryParameterValidator`). Their model is different, with one schema per parameter, `style`/`explode`, and objects spread over several keys. They keep sharing only `parseScalar` and `SchemaValidator`. The OAS 3.2 `in: querystring` parameter already reuses `FormUrlEncodedValidator`.
- Related: `FormUrlEncodedValidator` ignores the media type's `encoding` (`style`/`explode` per property, using the same rules as query parameters). If that is ever supported, it is the place where form and query parsing would share code.
- Check that the error messages and status codes of both validators stay the same, or name the differences in the release notes.


### Resolve the backend URL (destination) late

- Story: the `DispatchingInterceptor` runs in the transport chain before the proxy's flow and copies the target into `exc.getDestinations()`. With a target `url` without a path it is target + request path; a target `url` with a path is used as it is; with `host`/`port` it is `scheme://host:port` + request path; without a target it is the request URI. URL templates stay unevaluated until `HTTPClientInterceptor` calls `Target.applyModifications()` after the flow. Finally, `HttpClient.setRequestURI()` overwrites the request URI with the path and query of the destination.
- Problems:
  - Changes to the request URI in the flow do not reach the backend, only changes to the destination do. That is why the `rewriter` rewrites both the destinations and the request URI.
  - The unevaluated `${...}` of a target URL template travels through the whole flow. Every interceptor that parses a destination has to tolerate it. Cause of #3497 and #3531, see #3512.
  - The destination has two roles: backend URL (HTTP client, retries over several destinations, internal routing, `reverseProxying`) and "current request path". `webServer`, `RESTInterceptor`, the admin console, `WSDLPublisherInterceptor`, `oauth2Resource2` and `cache` take the path from the destination. That only works because the dispatcher copies the request URI when there is no target. With a target URL with a path, both roles diverge.
- Idea: like other gateways (nginx, Envoy, Spring Cloud Gateway), derive the backend URL as late as possible from the target and the current request path, after the template is evaluated. Interceptors that choose another backend (`balancer`, `destination`, `call`, `openapi` servers, `rest2Soap`, `wsdl2openapi`, ...) set it explicitly. The `rewriter` then rewrites only the request URI.
- To decide:
  - The model for a target URL with a path: used as it is (today), or target path + request path (Apache `ProxyPass`, Kong).
  - How interceptors that read the path from the destination get it: from the request URI or from a dedicated "routing path".
  - How several destinations (`balancer`, `RetryHandler` failover) and internal routing (`internal:` destinations, `RuleManager` matching internal proxies by the destination's authority) fit.
  - Path normalization and SSRF when combining target and request path (dot segments, `//x` as a network-path reference, encoded slashes `%2F`); checks in the flow (`if`, `openapi` validation, path-based authorization) must see the path that is sent to the backend.
- **Breaking**: interceptors and Groovy/SpEL scripts that read or write `exc.getDestinations()` in the flow see different values.

### Keep the request body while sending it

- Story: the HTTP/1 client keeps a copy of the request body whenever a retry is possible, which with the default `retries: 2` is always. `AbstractBody.write(out, true)` goes to `writeAlreadyRead()`, which reads the complete body into memory before the first byte goes to the backend. A slow or large upload adds its full transfer time to the latency.
- Measured locally: a 100 KB POST, sent by the client in 10 chunks 200 ms apart, through a gateway with the default HTTP client to a mock backend (ms from the client's first byte):

  | | streamed | master |
  |---|---|---|
  | backend receives headers / first body byte | **58** | 1,837 |
  | client sends last body byte | 1,831 | 1,834 |
  | backend receives last body byte | 1,831 | 1,837 |

- Dropping the copy is not an option. #3705 stopped keeping it for POST and PATCH, which was safe for retries: `RetryHandler` repeats a non-idempotent method only after a failure before anything was written (RFC 9110 §9.2.2). But then the request body could no longer be read in the response flow (scripts, templates, expressions): 500 `Cannot read body after it was streamed.` instead of 200. People writing an `apis.yaml` can't be expected to know about streaming, so the request body stays readable by default (#3750, decision 1). With `retries: 0` it is still streamed without a copy; the `retries` reference and the error message say to read it in the request flow to use it in the response flow (#3750, decisions 2 and 3). The code stays on branch `perf/stream-non-idempotent-request-bodies` (806dddb5c).
- Idea: keep the chunks while writing ("tee"). Each chunk read from the incoming stream is stored first and then written. The backend gets the first byte right away. Once the transfer is complete, the body is fully in memory, as it is today, so memory use does not change. Bodies written without a copy (responses to the client) stay unbuffered.
  - `enum BodyRetention { NONE, READABLE, REPLAYABLE }` and `AbstractBody.write(out, BodyRetention)`. The `boolean` overloads become `final` and delegate.
  - A hook `writeKeepingCopy()`. The default reads first, as today. `Body` and `ChunkedBody` tee.
  - `Http1ProtocolHandler`: `retries: 0` → `NONE`, idempotent method → `REPLAYABLE`, otherwise → `READABLE`.
  - A tee write that fails partway marks the body as streamed and clears the chunks.
  - Known interim limitation: for `REPLAYABLE` bodies this loses the retry after a partial failure (master retries, because the body is already complete). `Partial` (below) removes it.
  - HTTP/2 and `XmlDomBody` fall back to read-first.
- Later: send a partly sent body again. Instead of giving up on it, add a `Partial` `BodyState` between `Unread` and `Read`: the stored chunks are exactly the part taken from the stream so far, and the rest is still in the stream.
  - Sending again: write the stored chunks, then continue from the stream, storing and writing as before.
  - Reading: append the rest of the stream to the stored chunks.
  - `write`, `read`, `getContent`, `getContentAsStream`, `getLength` and `discard` have to handle `Partial`. `read()` must no longer clear the chunks first.
  - `ChunkedBody`'s own half-read mechanism (`bodyObserved` / `bodyComplete`) merges into the new state.
  - Observers (exchange store, shadowing) must not receive stored chunks a second time when the body is sent again.
  - A chunked body keeps its trailer when it is sent again.
  - HTTP/2 (`StreamInfo`, `writeMessageBody`) uses the same mechanism.
- To decide:
  - #3706 wants to read a retained request body completely before the header fields are sent, so that a request over the limit never reaches the backend. Tee sends the header fields first. Choose between "nothing over the limit reaches the backend" and "first byte early" (#3750, decision 4).
- Tests:
  - Plain and chunked bodies: a successful write followed by a read; a write that fails partway, followed by a second write, by a read and by a discard; a read failure during the write (stays sticky, like `Failed`); observer events fire exactly once.
  - Incremental forwarding: a body source that holds back its second chunk until the first chunk has reached the backend. `wasStreamed()` alone does not prove this, since it is set before anything is written.
  - `Expect: 100-continue` with a streamed body and default retries.
  - Idempotent request, tee write fails partway, `RetryHandler` retries: with the interim design the failure surfaces, with `Partial` the retry succeeds.

### Redesign of `call`

- Story: `call` sends a request built from the current message (method from the `method` attribute, all header fields except `Connection`, `Keep-Alive`, `Proxy-Connection`, `TE`, `Trailer` and `Upgrade`, and the body for `POST`, `PUT` and `PATCH`) and merges the answer back into the current message: the response body replaces the message body, and the response header fields overwrite the message's fields of the same name. Since #3842 it works on the response in the response flow. The callout's status code is not kept anywhere.
- Problems:
  - **Everything is copied out.** `Authorization`, `Cookie`, API keys and any other field the client sent go to the callout endpoint, which the client never addressed and which may belong to someone else. In the response flow, the backend response's fields (`Set-Cookie` with session IDs, internal fields) go out too. Fields named in `Connection` are sent as well, so the client cannot remove fields the gateway added. The user has to know this and remove fields beforehand, which also removes them from the message that goes on to the backend.
  - **Everything is merged back.** Fields of the callout response overwrite those of the message: a callout `Content-Type` replaces the request's, and a callout `Set-Cookie` lands on a request, where it means nothing (tutorial `orchestration/40-Authentication-Call.yaml` has to copy it to `Cookie` and then remove it). `setValue` keeps only the last of several fields with the same name, so the backend's `Set-Cookie` plus two from the callout leaves one.
  - **The message body is lost.** The callout body replaces the message body, so the original body is gone unless it was saved before (e.g. with `setProperty`). Combining the original body with the callout result in a `template` needs that workaround.
  - **Errors fail open.** A 401, 404 or 500 from the callout is merged like a 200 and the flow continues with the error body as message body. Only failures to get or decode the callout response (network errors, unknown host, undecodable body) abort with 500. The status code is not available to `if`, so the flow cannot react to it.
  - **Request flow and response flow behave differently** (since #3842), which is hard to see in the configuration. A `call` directly under `flow`, next to a target, runs twice and the second run replaces the target's response.
  - **No limits.** The outbound body is decoded with `MessageUtil.getContent` and the callout response is read with `readAllBytes`, both without the decompression and size limits that apply elsewhere (MEM-38).
  - **The request can't be built freely.** The body is always the current body, the method is fixed per element, and header fields can only be changed on the current message before the call.
- Options:
  - **A. Keep the merge, copy no header fields by default.** The callout gets only fields that are listed, e.g. `forwardHeaders: [Authorization, X-Request-Id]`, plus framing fields for the body. The body and the merge back stay as today. Smallest change; fixes the leak, not the merge or the errors.
  - **B. Keep the merge, but merge selectively.** Like A, plus a list of the callout response fields to copy back (default: none, or only `Content-Type` together with the body), `Set-Cookie` handled with `add` instead of `setValue`, and a status check: by default a callout status of 400 or above aborts with 502, with `failOnError: false` to opt out.
  - **C. Separate the callout completely.** `call` builds its own request (method, URL, header fields and body, each with expressions; nothing copied unless written) and stores the answer under a name, e.g. `call: { name: user, url: ..., headers: {...}, body: ... }`. Expressions read `calls.user.status`, `calls.user.header['X']`, `calls.user.json.id`. The current message stays unchanged; `setBody`, `setHeader` or `template` take what they need. This also removes the request/response flow difference.
  - **D. C with a convenience mode.** Like Azure APIM's `mode="new|copy"`: `new` (default) as C, `copy` starts from the current message's fields (without hop-by-hop fields and credentials). The result is always stored under the name; merging stays an explicit step.
- Prior art:
  - Azure APIM `send-request`: `mode="new"` (default) or `copy`, the answer is stored in `response-variable-name`, `ignore-error` controls failures.
  - Apigee ServiceCallout: separate request and response variables; the request is built explicitly; `continueOnError` for failures.
  - Kong `request-callout`: named callouts, `headers.forward` and `body.forward` default to `false`, results under `kong.ctx.shared.callouts.<name>`.
  - Envoy `ext_authz`: allow lists for the fields sent to the authorization service and for the fields copied back.
- To decide:
  - A/B (keeps today's merge model; breaks configurations that rely on forwarded or merged fields, or on error statuses passing through) or C/D (new model, breaking).
  - Default reaction to a callout error status: abort (which status for the client, 502?) or continue with the status exposed.
  - Name and syntax for accessing results in expressions (SpEL, Groovy, JSONPath, templates), and how long they live (exchange property).
  - Size limit for the callout response and for the decoded outbound body.
  - Whether `call` in the response flow needs anything special once results no longer merge.
  - Migration: the orchestration tutorials (`distribution/tutorials/orchestration/`) and the `call` reference docs.
- **Breaking** with C/D, and with A/B for configurations that rely on header fields being sent or merged, and with B for configurations that rely on error statuses passing through.

## Way back through the flow (Membrane 8.0.0)

### `internalRouting` in the flow of an API: take the way back from the configuration, or don't allow it there

- Story: `internalRouting` sends a request through the flow of an internal API and records the plugins it passed in a list on the exchange. The way back runs that list instead of following the configuration. All `internalRouting` instances share the list. The transport's own instance, which sits behind the flow of every API, is called first on the way back and, since #4091, runs all of it (before, the plugins ran twice). With `A, destination internal://x, internalRouting, D` and a plugin `C` in `x`, the request order is A, C, D, but the response order is C, D, A instead of D, C, A.
- Goal: the way back is the reverse of the configuration, as for every other plugin with children. `if` evaluates its condition again on the way back, and that alone decides whether its children are called. For `A, if { destination x, internalRouting }, D`:

  | Condition on request | Condition on response | Request | Response |
  |---|---|---|---|
  | true | true | A, C, D | D, C, A |
  | true | false | A, C, D | D, A |
  | false | true | A, D | D, C, A |

  A `chain` in place of `destination` and `internalRouting` already behaves like this.
- Problem: `internalRouting` has no attribute and takes the API from the destination on the exchange. On the way back that destination is gone, because routing replaced it with the target of `x`. If the condition was false on the request, it was never set.
- Option 1: name the API in the configuration, and require it when `internalRouting` is used in a flow:
  ```yaml
  flow:
    - internalRouting:
        api: x
    - setHeader: ...
  ```
  The way back runs the plugins of `x` in reverse, without anything recorded. A `destination` before it is no longer needed.
  - Pro: plugins can still run between the internal API and the backend.
  - Con: a second way to do what `chain` does, except that it also takes over the target of `x`.
- Option 2: don't allow `internalRouting` in a flow (`excludeFromFlow = true`), like `dispatching` and `userFeature`. A `destination` or `target` with `internal://x` still works through the transport's instance, and shared plugins go into a `chain`.
  - Pro: only one `internalRouting` is left, so the order problem can't occur. No new attribute.
  - Con: with only `destination: internal://x`, the plugins after it run before those of `x` on the request (A, D, C). To keep the order, the plugins of `x` have to move into a `chain`.
- Both options: the transport's instance still has to remember which APIs it routed to, because `destination`, `balancer` or `openapi` can choose them per request, e.g. `if { destination x } else { destination y }`. It needs only the APIs, not a list of plugins: those come from the flows of the APIs, in reverse.
- Suggestion: option 2, unless there is a use case for plugins between the internal API and the backend. No tutorial or example uses `internalRouting` in a flow.
- To decide:
  - Option 1 or 2.
  - With option 1, the plugins of `x` miss `handleAbort` when `internalRouting` is inside an `if`, `choose` or `for`, because these don't pass it on to their children. Today the transport's instance calls them if the backend call aborts. See the next section.
- Tests: the order on the way back for response and abort, the table above, an internal API that routes to another one, and an internal API that returns early.
- **Breaking**: option 1 for flows that use `internalRouting` without `api`, option 2 for all flows that use it. They fail at startup; name the replacement in the error message and the migration guide.

### Reject plugins that release something on the way back inside `if`, `choose`, `for` or `request`

- Story: `balancer` and `throttle` count running requests, `openTelemetry` ends its span. They do this in `handleResponse` and `handleAbort`. `if` and `choose` evaluate their condition again in the response flow, so a plugin that ran on the request can miss `handleResponse`. `if`, `choose` and `for` don't pass `handleAbort` on, and the children of `request` are never called on the way back. The request then stays counted as running, and nothing in the log points to it.
- Idea: fail at startup with a `ConfigurationException` that names the plugin and the alternative: put the plugin into an internal API and only the `destination` into the `if`, e.g. `if { destination internal://x }`. The transport's `internalRouting` then always calls the plugins of `x` on the way back, also on abort.
- Find nested plugins too, e.g. a `balancer` in a `chain` in an `if`, and with option 1 of the previous section also those of an API named in `internalRouting`.
- **Breaking**: configurations with one of these plugins inside a conditional or a `request` block fail at startup.
