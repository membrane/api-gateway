# Migrate to Membrane 7.10

See `distribution/release-notes/7.10.0.md` for the complete list of changes.

## Proxy ids

Every proxy can have an `id`, not only `api`. Ids are checked at startup:

- Ids must be unique. Two proxies with the same `id` stop the gateway. Before, two `api`s could
  share an id.
- An id may only contain letters, digits and `-`, `.`, `_` and `~`. Change ids such as `orders/v1`
  or `Order API`, e.g. to `orders-v1`.
- In XML configurations, an `id` attribute on a proxy element other than `api`, e.g.
  `<serviceProxy id="...">`, was only a Spring bean id. It is now the proxy's id and has to follow
  the rules above.

A proxy with an `id` but no `name` is shown with its id instead of a name generated from host, port
and path. This changes the `rule` label of the Prometheus metrics, log messages and the admin
console. Update dashboards and alerts that select on the old name, or set `name`.

`internal://<x>` and the admin API (`/api/<x>`) look up ids before names. If an id equals the name
of another proxy, these references now reach the proxy with the id. Rename one of them.

In the admin console, a proxy with an `id` is addressed by its id. A proxy without id and without a
port of its own, as in a `war` deployment, is addressed as `<name>:*`, e.g.
`/admin/service-proxy/show?name=Orders:*`. Update bookmarks and scripts that use these URLs.

## APIs without a port

`internal`, `kafkaConsumer` and `jmsConsumer` open no port and no longer accept `port`, `ip`,
`host`, `path` or `ssl`. A configuration that sets one of them fails to load with
`Invalid field '<key>' in <element>`. Remove these keys.

## `call` in the response flow

`call` in the response flow works on the response: the URL is evaluated against the response, the
response's header fields are sent, and `POST`, `PUT` and `PATCH` send the response body. The
endpoint's body replaces the response body, and its header fields replace the response's fields of
the same name, except `Set-Cookie`: the endpoint's cookies are added to those of the response. The
status code of the response is kept.

A `call` directly under `flow` runs in both flows: before the target and again after it. The
second call now sends the target's response and replaces its body. To call the endpoint only
before the target and keep the target's response, put the `call` under `request`:

```yaml
# before
flow:
  - call:
      url: http://localhost:3000/audit

# now
flow:
  - request:
      - call:
          url: http://localhost:3000/audit
```

## `limit`

- A request over the limit is answered with `413 Content Too Large`, a response over the limit is
  replaced by `502 Bad Gateway`. Before, both got `500`. Adapt clients and monitoring that check
  for `500`.
- A body up to `maxBodyLength` is held in memory while it passes, unless it has a known length and
  no `Content-Encoding`. Streamed responses, such as server-sent events, are held back until they
  end. Place `limit` in the `request` flow to limit only requests.
- A body compressed with gzip, deflate or br must stay within `maxBodyLength` both as received and
  once decoded.

## Invalid backend responses

- A backend response whose body cannot be read or decoded, e.g. a broken `Content-Encoding` or
  chunked framing, or a connection closed in the middle of the body, is answered with
  `502 Bad Gateway` instead of `500`. A body that was received intact but does not parse, e.g.
  malformed JSON, XML or SOAP, is still answered with `500`.
- These responses, and a backend connection that is reset or closed before the response is
  complete, have the problem type `https://membrane-api.io/problems/gateway` instead of
  `https://membrane-api.io/problems/internal`.

Adapt clients and monitoring that check for `500` or for the `internal` type.

## HTTP requests

- The parts of a request line must be separated by exactly one space. A line with two spaces, a
  tab or a trailing space is answered with `400`.
- An HTTP/1.1 request without `Host`, with more than one `Host`, or with a `Host` value that is not
  `host[:port]` is answered with `400`. Clients and scripts that send raw HTTP/1.1 requests have to
  send `Host`.
- An HTTP/1 message may have at most 100 header fields. A request with more is answered with `431`,
  a backend response with more with `502`. Change the limit with the system property
  `membrane.core.http.header.maxfields`; `0` or less turns it off.

## `Connection` and hop-by-hop fields

The hop-by-hop fields `Keep-Alive`, `Proxy-Connection`, `TE` and `Trailer`, and `Upgrade` unless an
upgrade is requested, are removed when a request or response arrives, together with the fields
`Connection` names. Plugins and scripts no longer see them, and they are not forwarded. Fields a
plugin sets in the flow are still sent. `Host`, `Content-Length`, `Transfer-Encoding` and the
forwarding fields `X-Forwarded-For`, `X-Forwarded-Host`, `X-Forwarded-Proto` and `Forwarded` stay,
even when `Connection` names them.

`Connection` is replaced with Membrane's own options when a message is sent on, so a `Connection`
field set in the flow is not sent. A `Connection: close` set on a request no longer closes the
connection to the backend. One set on a response still closes the connection to the client.

## Client certificates on shared TLS ports

- `ssl` with `keyGenerator` or `acme` rejects `clientAuth` at startup. Remove `clientAuth`; Membrane
  then no longer requests a client certificate. To keep client authentication, use a `keystore` or
  `key` instead.
- On a TLS port shared by several APIs, an API with `clientAuth: need` answers `421 Misdirected
  Request` to requests whose TLS handshake did not check the client certificate the same way, a
  forward proxy `403`. The handshake is done by the first API whose certificate covers the host
  name the client sends (SNI), or, without SNI, by the API marked `useAsDefault` or the first one.
  When several APIs share a wildcard certificate, or a certificate without DNS names, only the
  first of them does the handshakes. If such APIs differ in `clientAuth` or trust store, give them
  certificates whose names do not overlap, or separate ports. Membrane logs a warning at startup
  for such configurations.

## Content-Type checks of `jsonProtection`, `xmlProtection` and `sqlInjectionProtection`

A body with an ambiguous Content-Type is rejected with `400` (`502` for a response from
`sqlInjectionProtection`), whatever `otherContentTypes` says. With `onDetect: warn`,
`sqlInjectionProtection` only logs it. Ambiguous means:

- several Content-Type header fields, even identical ones
- a type that does not parse, e.g. `image/png,application/json`
- a charset among parameters that do not parse, e.g. `application/xml;;charset=ISO-8859-1`
- a parameter repeated with different values, e.g. `charset=utf-8; charset=iso-8859-1`
- `boundary`, `charset`, `start` or `type` in the RFC 2231 form, e.g. `boundary*=''b`

Clients have to send a single, plain Content-Type.

## `json2Xml` accepts only standard JSON

The body must be exactly one standard JSON value. Data after the first value, trailing commas,
unquoted keys, single quotes and plain text are rejected with `400` in a request and `500` in a
response, and so is an empty body with a JSON Content-Type. Clients have to send valid JSON. A
`204`, `304` or other response that has no body by HTTP, and the response to a `HEAD` request,
still pass through unchanged.

## OpenAPI validation of `+json` media types

Bodies declared with a `+json` media type, e.g. `application/merge-patch+json` or
`application/problem+json`, are validated against their schema like `application/json`. Before,
they were not validated. Requests that passed may now be answered with `400`; fix the clients or
the schema.

## SpEL in YAML `bean` values

A `value` of a `bean` property or constructor argument that contains `#{` is evaluated as a SpEL
expression. A literal value with `#{`, e.g. in a password, may fail to parse or produce a different
value. Pass such a value in an environment variable instead, e.g. `value: "#{env.DB_PASSWORD}"`.

## `rateLimiter`: `trustedProxyList` includes the connecting proxy

`trustedProxyList` lists every trusted proxy, including the one that connects to Membrane. The
`rateLimiter` uses `X-Forwarded-For` only for requests from an address in the list. The client
address is then the first address that is not in the list, searched from the end of the header.
Requests are counted by the client address unless a `keyExpression` yields a key. Each trusted proxy
must append the address it received the request from to `X-Forwarded-For`.

Before, the list had to match the end of `X-Forwarded-For` without the connecting proxy. If you
configured it that way, add the address of the proxy in front of Membrane:

```yaml
rateLimiter:
  trustForwardedFor: true
  trustedProxyList: 10.0.0.1,10.0.0.2   # 10.0.0.2 connects to Membrane
```

Otherwise requests counted by client address are all counted by the address of that proxy.

The list may contain IP addresses only. Before, a host name in the list could match an entry of
`X-Forwarded-For`; now it never matches, and Membrane logs a warning at startup. Replace host names
with the addresses of the proxies.

## `rateLimiter`: `trustedProxyCount` includes the connecting proxy

`trustedProxyCount` counts every trusted proxy, including the one that connects to Membrane, so it
is 1 for a single load balancer. With 0, `X-Forwarded-For` is ignored and requests are counted by
the address of the connection. Before, the count excluded the connecting proxy. If you configured it
that way, add 1:

```yaml
rateLimiter:
  trustForwardedFor: true
  trustedProxyCount: 1   # a single load balancer, before: 0
```

Membrane logs a warning at startup when `trustForwardedFor` is true and `trustedProxyCount` is 0
without a `trustedProxyList`.

## Java API

- Subclasses of `AbstractBody` have to implement `readChunksWithin(long maxLength)` instead of
  `readLocal()`.
- `LimitInterceptor.LengthLimitingStream` is removed. Use `Message.checkBodyLength(long)` or
  `AbstractBody.readUpTo(long)`.
- `Header.getContentEncoding()` is deprecated and will be removed in 8.0. Use
  `getContentCodings()`.

# Migrate to Membrane 7.9

See `distribution/release-notes/7.9.0.md` for the complete list of changes.

## SOAP faults of the WSDL `validator`

A `validator` with `wsdl` no longer answers a rejected message with `200`:

| Rejected message | SOAP 1.1                         | SOAP 1.2                                   |
|------------------|----------------------------------|--------------------------------------------|
| Request          | `500`, `Client` fault            | `400`, `Sender` fault                      |
| Response         | `500`, `Server` fault            | `500`, `Receiver` fault                    |

A SOAP 1.2 fault is sent with `Content-Type: application/soap+xml` instead of `text/xml`.
Adapt clients, monitoring and scripts that treated `200` with a fault body as a validation error,
or that expect a `Client`/`Sender` fault for an invalid backend response.

## Redis over TLS

Membrane now uses Jedis 8.

- `redis` with `ssl: true` checks that the server certificate names the configured `host`. A
  connector that connects by IP address, or by a name the certificate does not list, fails to
  connect. Set `host` to a name in the certificate, or issue a certificate for the `host`.
- `redis` with `useSentinels: true` honors `ssl: true`: the connections to the Sentinels and to the
  master use TLS. Before, `ssl` was ignored there. If your Sentinels or master don't speak TLS,
  remove `ssl: true`. If they do, the certificate of every Redis instance that can become master
  must name the address the Sentinels announce for it. Sentinel announces IP addresses unless it
  monitors the master by host name and the replicas announce host names:

  ```
  # sentinel.conf
  sentinel resolve-hostnames yes
  sentinel announce-hostnames yes
  sentinel monitor mymaster redis-1.example.com 6379 2

  # redis.conf of each replica
  replica-announce-ip redis-2.example.com
  ```

## `rewriter` redirects with a group in the host

A redirect may only go to the host of the request or to the scheme and host written literally in
`to`. A `to` with a group inside the host, e.g. `https://$1.example.com/`, answers every request
with `400`. Write one rule per target host instead:

```yaml
rewriter:
  - from: ^/tenant-a/(.*)
    to: https://tenant-a.example.com/$1
  - from: ^/tenant-b/(.*)
    to: https://tenant-b.example.com/$1
```

## `rateLimiter` sets the quota headers

Responses to requests that passed a `rateLimiter` carry `X-RateLimit-Limit`,
`X-RateLimit-Remaining`, `X-RateLimit-Reset` and `X-RateLimit-Duration` for the limiter's quota.
Headers of the same name sent by the backend are replaced. If clients rely on the backend's own
quota headers, don't put a `rateLimiter` in front of that backend, or have the backend send them
under other names.

## HTTP message framing

- A message with a transfer coding other than `chunked`, e.g. `Transfer-Encoding: gzip, chunked`,
  is rejected: a request with `501`, a backend response with `502`. Use `Content-Encoding` for
  compression instead.
- Chunked bodies must follow RFC 9112 exactly: every chunk-size line, chunk, trailer line and the
  end of the body ends with CRLF, and the chunk size consists of hexadecimal digits only. Other
  framing is rejected; there is no option to accept it. Fix clients and backends that send it.
- A CR in a request, status or header line that is not followed by LF is rejected, with `400` for a
  request and `502` for a backend response.

## Discarded message bodies

Reading a message body that was discarded, e.g. a request body the gateway did not need to answer
the request, fails like reading a body that was streamed. Before, it returned an empty body or the
part read before the discard. Scripts and plugins that read its content, e.g. with
`getBodyAsStringDecoded()` or `getContent()`, get an exception. With
`memoryExchangeStore`, the admin console shows an error for such a body instead of an empty one.

## Exchange stores and HTTP/2

With `bodyExceedingMaxSizeStrategy: ERROR`, exchange stores apply `maxBodySize` to HTTP/2 bodies
as well. An HTTP/2 message whose body exceeds the limit fails instead of passing through. Raise
`maxBodySize` or use `TRUNCATE` if large HTTP/2 bodies are expected.

# Migrate to Membrane 7.8.1

See `distribution/release-notes/7.8.1.md` for the complete list of changes.

## Admin console actions accept only POST

Admin console actions that change the router, e.g. `/admin/service-proxy/save`, `/admin/proxy/delete`
or `/admin/node/up`, answer `405` unless they use POST. Switch scripts that call them to POST and
keep the parameters in the query string:

```sh
curl -X POST -u admin:membrane "localhost:9000/admin/node/down?balancer=Default&cluster=Default&host=node1.example.com&port=8080"
```

`node/up`, `node/down`, `node/takeout` and `node/reset` answer `404` for an unknown cluster or node
instead of adding it. Add nodes with `node/save` or the `clusterNotification` plugin.

## Cluster manager accepts only POST

`clusterNotification` answers requests to `/clustermanager/up`, `/down` and `/takeout` with `405`
unless they use POST. Switch scripts and node agents to POST and keep the parameters in the query string:

```sh
curl -X POST "localhost:9000/clustermanager/up?host=node1.example.com&port=8080"
```

`down` and `takeout` answer `404` for a node that is not registered. Register it with `up` first.

## Admin console and cluster manager behind a TLS-terminating proxy

The admin console and the cluster manager compare a browser's `Origin` with the scheme, host and port
the request reached Membrane with. If a reverse proxy or servlet container terminates TLS in front
of Membrane, let it set `X-Forwarded-Proto: https`. If it rewrites `Host`, let it set
`X-Forwarded-Host` to the original host. Otherwise browsers that send `Origin` but no
`Sec-Fetch-Site` get `403` when they change state.

## JSON validation

This affects the JSON Schema `validator`, `openapi` validation and `jsonRPCProtection`:

- A body with data after the first JSON value, e.g. `{"a":1}{"b":2}` or JSON Lines/NDJSON, is
  rejected.
- JSON bodies are read as UTF-8 (or UTF-16/32), and the `charset` of the Content-Type is ignored. A
  body encoded e.g. as ISO-8859-1 with non-ASCII characters is rejected as invalid JSON.

Errors of the JSON Schema `validator` no longer contain `node`; use `pointer` to locate the error.
At most 10 errors are reported, plus `"errorsTruncated": true` if there are more.

## OpenAPI validation

- `minimum`, `maximum`, `exclusiveMinimum`, `exclusiveMaximum` and `multipleOf` apply only to
  numbers. Query parameters, form fields and XML values without a `type` are strings and are no
  longer checked against them; declare `type: integer` or `type: number`.
- `multipart/form-data`: a part with a media range as Content-Type (`application/*`) is rejected.
  An object or array part sent as e.g. `text/plain` is rejected unless the `encoding` of the part
  declares that Content-Type.
- XML bodies: with `additionalProperties: false`, attributes and child elements that no property
  maps to are rejected instead of dropped.

## `xmlProtection` rejects entity declarations

A `DOCTYPE` that declares an entity, also an internal one like `<!ENTITY e "x">`, is rejected,
whatever `removeDTD` is set to. Clients have to send such documents without entity declarations.

## Plugins

- `javascript` with GraalVM: objects created by a script can't be used after it has finished.
  Store them as strings, e.g. `property.put('order', JSON.stringify(order))`.
- `javascript` with Rhino: whole numbers created in the script are passed to Java as floating point
  numbers: `({id: 7})` sets the body to `{"id":7.0}`. A syntax error now stops Membrane from
  starting.
- `javascript`: a script that ends with an array sets the body to that array. End it with
  `CONTINUE` to leave the message unchanged.
- `rhino-engine` (JSR 223) is no longer bundled. Add it to `lib` if custom code uses
  `getEngineByName("rhino")`.
- `soapBody`: values inserted with `${...}` are XML-escaped also with a non-XML `contentType`, so
  XML markup in a string value is no longer inserted as markup.
- `cors`: `allowAll` together with `credentials`, or an invalid origin, is a configuration error at
  startup.
- `llmGateway`: with policies or a user store, requests to endpoints the restrictions can't be
  applied to, e.g. `/v1/embeddings`, are rejected with `400`.
- `prometheus`: the `version` label of `membrane_info` contains the version as it is, e.g. `7.8.1`
  instead of `__8_1`. Adapt queries and alerts that filter on it.

# Migrate to Membrane 7.8

This guide explains how to migrate existing Membrane installations to **Membrane 7.8**.
See `distribution/release-notes/7.8.0.md` for the complete list of changes.

## Configuration errors at startup

Some mistakes that used to fail per request now stop Membrane from starting. Check the log after
the update:

| Log message                                                        | Fix                                                                                                                       |
|--------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------|
| `Paths ... of OpenAPI ... are identical, they differ only in parameter names.` | Use the same parameter names in equivalent OpenAPI paths (`/pets/{id}` and `/pets/{petId}`) or merge them.  |
| `Cannot use path ... as URI template`                              | Remove stray braces (`/a/{b}}`) and duplicate parameters (`/{id}/{id}`).                                                  |
| `One bean was asked. But found 2 beans of class ...XmlConfig`      | Merge the global `xmlConfig`s in `components` into one, or reference the others with `$ref` from the plugins that need them. |
| `Invalid target URL: ...`                                          | Fix the `url` of the `target`.                                                                                            |
| *(error about the missing Kafka extension)*                        | Put the Membrane Kafka Extension on the classpath when using `kafkaProducer` or `kafkaConsumer`.                          |

The OpenAPI path check only applies when requests or responses are validated. As a stopgap, turn
validation off for that OpenAPI.

## URI templates match literally

Paths with templates (`api` `path` and OpenAPI paths) no longer treat `.`, `+`, `$`, `(`, `)` or `*`
as regular expression characters: `/files/{name}.json` no longer matches `/files/aXjson`. If you
relied on a regular expression, set `isRegExp: true`:

```yaml
api:
  port: 2000
  path:
    uri: /files/.*\.json
    isRegExp: true
```

A `+` in a path parameter is no longer decoded to a space, and an unescaped `#` no longer matches a
path parameter.

## `rewriter` no longer rewrites target URLs with a path

A `target` `url` with a path, like `http://backend.example.com/api/orders`, is used as it is.
Mappings that matched the path of the target URL have no effect anymore; put the path into the
target URL instead. Redirect rules are matched against the request path, not the destination.

## XPath and JSONPath read the body according to its Content-Type

This affects `if`, `choose`, the API `test`, `for`, `setHeader`, `setProperty`, the `keyExpression`
of `rateLimiter` and `${...}` templates:

- XPath parses XML, JSONPath parses JSON. A body without Content-Type or with `text/plain` is parsed
  as well. Other media types and empty bodies are evaluated against an empty document/object.
- A body that does not parse is rejected with `400` (request) or `502` (response) instead of `500`.
- JSONPath returns `null` instead of `""` for a missing field.

Make sure clients send the right `Content-Type`, e.g. `curl -H 'Content-Type: application/json'`.

## `xpath()` uses the plugin's `xmlConfig`

The `xpath()` function of SpEL and Groovy now uses the `xmlConfig` of its plugin and falls back to
the global one only when the plugin has none. A prefix declared only in the global `xmlConfig` is
not found in a plugin with its own `xmlConfig`; declare it there as well.

## `APIsJSON` replaced by `apisJson`

`APIsJSON` is removed. The new `apisJson` plugin follows APIs.json 0.24:

| `APIsJSON`       | `apisJson`                                            |
|------------------|-------------------------------------------------------|
| `collectionName` | `name`                                                |
| `rootDomain`     | removed                                               |
| `apisJsonUrl`    | `baseUrl` (without it, URLs come from the `Host` header) |

```yaml
# before
APIsJSON:
  collectionId: shop
  collectionName: Example Shop
  rootDomain: example
  apisJsonUrl: https://api.example.com/apis.json

# now
apisJson:
  collectionId: shop
  name: Example Shop
  baseUrl: https://api.example.com
```

See `distribution/tutorials/discovery/10-APIs-JSON.yaml`.

## Routing

- A path with an encoded `;`, `/` or `\` (`%3B`, `%2F`, `%5C`) is rejected with `400` if decoding
  it would select another API, OpenAPI document or validated OpenAPI path.
- An absolute-form request (`GET http://a.example.com/orders`) is routed by the host of the request
  target instead of the `Host` header, and the `Host` header is replaced with it.
- A regular expression `path` (`isRegExp: true`) of an `api` no longer ignores a trailing slash:
  `^/foo$` matches `/foo` but not `/foo/`. Write `^/foo/?$` to accept both. It is also no longer
  matched as a prefix: `/foo` no longer routes `/foo/bar`; write `/foo.*` for that. Regular
  expression paths of a `serviceProxy` are unchanged.

## OpenAPI validation

- Properties not allowed by `additionalProperties: false` or `unevaluatedProperties: false` are
  reported one error per property, at the property (`REQUEST/BODY#/color`). Adapt clients that
  parse the error location or message.
- OpenAPI 3.1/3.2: `patternProperties` regexes are no longer anchored. Add `^` and `$` to match
  whole property names.
- OpenAPI 3.1/3.2: a boolean schema `false` now rejects every value, and `enum`/`const` are checked
  for every type. Requests that passed before may now be rejected.

## WSDL validation

The SOAP envelope structure is validated: the `Header` must come before the `Body`, only one
`Header` and one `Body`, both in the namespace of the `Envelope`, namespace-qualified header
blocks, and a `Fault` must be alone in the `Body`. Fix clients or backends that send such messages.

## Plugins

- `rateLimiter`: if the `keyExpression` fails or yields no value, the request is counted by client
  IP instead of a shared `unknown` key.
- `xmlContentFilter` and `soapStackTraceFilter`: a body that cannot be parsed (including any body
  with a `DOCTYPE`) is rejected with `400` (request) or `500` (response) instead of being forwarded
  unfiltered.

## WebSockets

With frame interceptors (`wsLog`, `wsStompReassembler`, `wsInterceptor`):

- Messages are limited to 16 MiB. Raise the limit with `maxMessageSize` on `webSocket` if needed.
- `permessage-deflate` is no longer negotiated. A `groovy` plugin that removed
  `Sec-WebSocket-Extensions` can be dropped.
- A failing interceptor closes the connection with status `1011`.
- Interceptors are initialized once at startup, not per connection. Custom `wsInterceptor`s must
  keep per-connection state elsewhere.

Upgraded connections are no longer closed by `connection.soTimeout` on the backend side.

## Java API (when using Membrane as a library)

- `WebSocketFrame.tryRead` takes the maximum payload size and throws `WebSocketFrameTooLargeException`.
- `WebSocketConnection.onMessage` is only called for text and binary messages;
  `WEBSOCKET_CLOSED_POLL_INTERVAL_MILLISECONDS` is removed.
- `StreamPumpStats` is per router: use `router.getStatistics().getStreamPumpStats()`.
- The `Router` parameter is removed from `TemplateExchangeExpression.newInstance`, the constructors
  of `XPathExchangeExpression` and `JsonpathExchangeExpression`, and `Target.applyModifications`.

---

# Migrate to Membrane 7.6

This guide explains how to migrate existing Membrane installations to **Membrane 7.6**.

## Interceptors: rejected requests now use `ABORT`, not `RETURN`

Built-in protection interceptors (e.g. `jsonRpcProtection`, `mcpProtection`) that reject a request
now return `Outcome.ABORT` instead of `Outcome.RETURN` from `handleRequest()`. With `ABORT`, the
already-invoked interceptors see `handleAbort()` instead of `handleResponse()`, and a rejected
request can no longer produce an unfiltered backend response — closing a gap where a failed
interceptor allowed the backend response to reach the client unfiltered.

If you have custom Java interceptors that branch on `Outcome.RETURN`/`Outcome.ABORT`, or that
inspect the exchange in `handleResponse()` expecting to see requests rejected by these
interceptors, update them to handle `handleAbort()` instead.

## RouterCLI: `generate-jwk` now restricts the private key file to its owner

`generate-jwk` now writes the private JWK file with owner-only permissions (`rw-------` on POSIX
systems), including when an existing file is replaced with `-overwrite`. Previously the file was
created with the process's default (often world-readable) permissions. If a script or deployment
step depends on the private key file being group- or world-readable, adjust its permissions
explicitly after generation instead of relying on the previous default.

---

# Migrate to Membrane 7.1

This guide explains how to migrate existing Membrane installations to **Membrane 7.1**.
Most breaking changes in **7.1** are **YAML-related**, so they mainly affect upgrades from **Membrane 7.x (YAML)** to **7.1**.

## Recommended Migration Strategy

1. **Start from your current version:**
    * **Coming from Membrane 6.x:** follow the [Migration Guide from Membrane 6.X to 7](#migration-guide-from-membrane-6x-to-7) first, then apply the 7.1 changes from this guide.
    * **Already on Membrane 7.x:** apply the changes from this guide.

2. **Decide on your configuration format**
    * **Staying on XML:** remove deprecated interceptors/syntax as listed and apply only the non-YAML changes.
    * **Using / moving to YAML:** migrate your YAML to the 7.1 syntax described here. If you’re coming from 6.x, use this guide as the “target YAML syntax”, but don’t skip the additional breaking changes covered in the [Migration Guide from Membrane 6.X to 7](#migration-guide-from-membrane-6x-to-7) .

## Removed Interceptors and Plugins

The following legacy interceptors have been removed:

| Removed                     | Replacement |
|-----------------------------|-------------|
| `MethodOverrideInterceptor` | -           |

Remove these elements from your configuration and replace them with modern equivalents.

## Groovy
- Return string from script does not set a content type of `text/html` anymore. User has to set the content type manually.

## ApiKey extractors:
- Replace `headerExtractor: \n    name: <value>` with `header: <value>`
- Replace `queryParamExtractor: \n    name: <value>` with `query: <value>`
```yaml
# before
apiKey: 
  extractors:
    - headerExtractor: 
        name: X-API-KEY
    - queryParamExtractor: 
        name: api-key

# now 
apiKey:
  extractors:
    - header: X-API-KEY
    - query: api-key
```

## fileUserDataProvider
- rename `fileUserDataProvider` to `htpasswdFileProvider`
- rename `htpasswdPath` to `location`
```yaml
# before
fileUserDataProvider:
  htpasswdPath: .htpasswd

# now
htpasswdFileProvider: 
  location: .htpasswd 
```

## YAML configuration syntax in list elements

* List items can now be written in *inline form* if the list accepts **exactly one** allowed element type (no polymorphic candidates) and the element is neither `collapsed` nor `noEnvelope`.
* The old wrapper form remains supported: `- <kind>: { ... }`.

```yaml
# before
properties:
  - property:
      name: driverClassName
      value: org.h2.Driver
  - property:
      name: url
      value: jdbc:h2:./membranedb;AUTO_SERVER=TRUE

# now 
properties:
  - name: driverClassName
    value: org.h2.Driver
  - name: url
    value: jdbc:h2:./membranedb;AUTO_SERVER=TRUE
```


## OpenApi
Renamed `specs` to `openapi`.

**Before:**
```yaml
# before
api:
    port: 2000
    specs:
      - openapi:
          location: fruitshop-api.yml
          validateRequests: "yes"

# now (using the inline list item form)
api:
  port: 2000
  openapi:
    - location: fruitshop-api.yml
      validateRequests: "yes"
```

## setCookie
- Use `noEnvelope` for `cookies` list
```yaml
# before
setCookies:
  cookies:
    - cookie:
        name: foo
        value: bar
        secure: false

# now (using the inline list item form)
setCookies:
  - name: foo
    value: bar
    secure: false
```

## balancer
- `clustersFromSpring` was renamed to `clusters`
- the extra `clusters` list layer was removed (you now define clusters directly)
```yaml
# before
balancer:
  clustersFromSpring:
    - clusters:
        - cluster:
            nodes:
              - node:
                  host: localhost
                  port: 4000
              - node:
                  host: localhost
                  port: 4001

# now (using the inline list item form)
balancer:
  clusters:
    - nodes:
        - host: localhost
          port: 4000
        - host: localhost
          port: 4001
```

## choose
- `cases:` is gone (the case list is now **noEnvelope** under `choose`)
- `otherwise` is now a **list item** inside `choose`
- Only **one** `otherwise` is allowed, and it must be the **last** item of the list
```yaml
# before
choose:
  cases:
    - case:
        test: foo
        flow:
          - log: {}
  otherwise:
    - return: {}

# now
choose:
  - case:
      test: foo
      flow:
        - log: {}
  - otherwise:
      - return: {}
```

## chainDef and chain
- `chainDef` was removed.
- Define chains with `chain` and reference them like any other component via `$ref`.
```yaml
# before
components:
  log:
    chainDef:
      flow:
        - log: {}
---
api:
  port: 2000
  flow:
    - chain:
        ref: '#/components/log'

```
```yaml
# now
components:
  log:
    chain:
      - log: {}
---
api:
  port: 2000
  flow:
    - $ref: '#/components/log'
```

### YAML configuration for Elements with exactly one configurable Attribute
Some Elements with **exactly one** configurable Attribute can now be configured inline. This **does not** apply to all elements with exactly one configurable Attribute.

The supported elements are: `api.description`, `publicURL`, `headerFilter.include`, `headerFilter.exclude`, `keyTable`, `scopeTable`, `accessControl.allow`, `accessControl.deny`, `counter`, `mutation`, `header` (ApiKey extractor), `query` (ApiKey extractor)

#### headerFilter
```yaml
# before
headerFilter:
  rules:
    - include:
        pattern: "X-XSS-Protection"
    - exclude:
        pattern: "X-.*"

# now 
headerFilter:
  rules:
    - include: "X-XSS-Protection"
    - exclude: "X-.*"
```

#### mutation
```yaml
# before
graphQLProtection: 
  disallow:
    - mutation: 
        name: foo

# now
graphQLProtection:
  disallow:
    - mutation: foo
```

#### counter
```yaml
# before 
counter: 
  name: mock1

# now
counter: mock1
```

#### keyTable
```yaml
# before
apiKey: 
  stores:
    - databaseApiKeyStore: 
        keyTable: 
          name: foo

# now
apiKey:
  stores:
    - databaseApiKeyStore:
        keyTable: foo
```

#### scopeTable
```yaml
# before
apiKey: 
  stores:
    - databaseApiKeyStore: 
        scopeTable: 
          name: foo

# now 
apiKey:
  stores:
    - databaseApiKeyStore:
        scopeTable: foo
```

#### publicURL
```yaml
# before
publicURL: 
  publicURL: /foo

# now
publicURL: /foo
```

#### api.description
```yaml
# before 
api: 
  description: 
    content: Demo Api

# now 
api:
  description: Demo Api
```

---

# Migration Guide from Membrane 6.X to 7

This guide describes how to migrate existing Membrane installations from version 6 to version 7.  
Membrane 7 introduces a new YAML based configuration model and a significantly modernized internal architecture.  
XML based configurations remain supported, but some legacy features and APIs have been removed.

## 1. Recommended Migration Strategy

- Upgrade Membrane to 7.x with your existing XML configuration. Remove all deprecated interceptors and syntax listed below.
- Try to startup Membrane with the old configuration and look at logs and potential configuration errors.
- Gradually migrate APIs from XML to YAML using the tutorials as templates or keep the XML configuration.
- Update scripts, monitoring and CI pipelines to reflect the new JMX and configuration model.

## 2. Configuration Model

- YAML as First Class Configuration Format
- Membrane 7 introduces a new YAML based configuration format that replaces most use cases of `proxies.xml`.
- You are encouraged to migrate to YAML, but existing XML configurations continue to work.
- To use existing XML configurations, just remove the `apis.yaml` file in the `conf` directory. Most of the XML configurations will work without changes.


### 2.1 Router Configuration
Router settings are now configured via the `configuration` element.

Example:
```xml
<!-- before -->
<router production="true" />

        <!-- now -->
<router>
<configuration production="true" />
</router>
```

## 3. Removed Interceptors and Plugins

The following legacy interceptors have been removed:

| Removed                   | Replacement                                                                 |
|---------------------------|-----------------------------------------------------------------------------|
| `gateKeeperClient`        | Gatekeeper is not supported anymore                                         |
| `wadl`                    | Use OpenAPI                                                                 |
| `xmlSessionIdExtractor`   | Use language based session handling. See tutorials/loadbalancing/30-Sticky-Sessions.yaml |
| `telekomSMSTokenProvider` | The SMS provider doesn't offer the needed SMS service anymore.              | 
| `groovyTemplate`          | `template` offers the same functionality including Groovy language support. |
| `urlNormalizer`           | -                                                                           |

Remove these elements from your configuration and replace them with modern equivalents.

## 4. AccessControl

* The ACL for `accessControl` is now defined inline in the YAML/XML configuration (no external `acl.xml`).
* ACL rules do not match URIs/paths anymore. Use separate API entries for different paths and define `accessControl` per API.
* Rules match only the peer IP/CIDR (IPv4/IPv6) or hostname (regex). First match wins. If nothing matches, access is denied.

Example:

```yaml
api:
  port: 2000
  path:
    uri: /foo
  flow:
    - accessControl:
        - allow: "^localhost$"
---
api:
  port: 2000
  path:
    uri: /bar
  flow:
    - accessControl:
        - deny: 127.0.0.1
        - allow: ::1
```


## 5. Internal Routing

Instead of:

```xml
<target url="service:a"/>
```

use:

```xml
<target url="internal://a"/>
```

## 6. Logging

Instead of `<log headerOnly="true"/>` use `<log body="false"/>`.

## 7. Scripting

### 7.1 Groovy Expressions

`${header}` now returns a `Map<String,String>` instead of an object of class `Header`. Use `$header['x-foo']` instead of `$header.getFirstValue('x-foo')`.

Instead of:

```groovy
headers.getFirst("X-My-Header")
```

use now:

```
headers['X-My-Header']
```

## 7.2. SpEL Expressions

- `headers.foo` delivered only the first value of the header `foo`. Now it returns a comma separated list of values.
- A nonexisting header like `header['x-unknown']` returned an empty string. Now it returns `null`.

## 8. JMX

The JMX ObjectName format has changed to: `io.membrane-api:00=routers, name=`


## 9. Java Interfaces

- `ValidatorInterceptor` the `FailureHandler` has been removed. Logging and error handling must now be implemented directly inside validators.
- The return type of `HttpClient#call` has changed. The `HttpClient` call method no longer returns an `Exchange`. Use the one from the parameters instead, it is the same instance.

    ```java
    // Membrane 6
    public Exchange call(Exchange exc) throws Exception;
    
    // Membrane 7
    public void call(Exchange exc) throws Exception;
    ```
- `HttpClientInterceptor.setAdjustHeader(boolean)` has been removed. Header adjustment is now configured via `HttpClientConfiguration`.

---

# Migration from 5.X to 6

## Swagger 2

The `<swagger>` proxy is no longer supported. The new `api` proxy also supports Swagger version 2.

## Scripting

Spring Expression Language (SpEL) is now the default for `<setHeader>`, `<if>`, `<setProperty>`. ...

## setHeader

If there is no message to set a header, now an exception is thrown.

## InternalProxy

`<internalProxy>` is renamed to `<internal>`. To reference an internal proxy use the protocol `internal://name`.

Instead of:

```xml
<target url="service:a"/>
```

use:

```xml
<target url="internal://a"/>
```

See: examples/routing-traffic/internalproxy

## xPAth and xPathExtractor
Both plugins were removed. Use `<setHeader>` or `<setProperty>` with language `xpath` instead.

## Content Based Router

The content based router has been removed. Use `<if>` and `<destination>` instead.

See: examples/routing-traffic/content-based-router

## Log

Instead of `headerOnly="true"` use `body="false"` in the `<log>` plugin.

## Groovy

Use `$property.foo` instead of `$foo`. Fields are not accessible just by name.

## OAuth2Resource removal

Rename `<oauth2Resource>` to `<oauth2Resource2>`.

Remove the `publicURL` attribute from it: It will be automatically computed from the incoming `Host` header.

## Error Messages

Almost all error messages are now in ProblemJson format.

## Monitoring

Default naming scheme for `<serviceProxys>` has changed. This might affect existing filters in log aggregation systems and/or monitoring dashboards, e.g. in Prometheus/Grafana.")

## Internal API

- `Interceptor.handleRquest()` and `handleRquest()` aren't throwing any exception anymore
- `ConditionalInterceptor` is renamed in `IfInterceptor`

## `jwtSign`
- `expiryTime` has been renamed to `expirySeconds`.
- HTTP response in case of JWT validation failure was changed to Problem JSON.