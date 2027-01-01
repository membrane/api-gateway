# Architecture Decision Log

## ADR-012 Request Path Canonicalization for Routing

Status: PROPOSED
Date: 2026-10-07

### Context

GHSA-9m3q-j7rj-q639: an API was selected by the request path as the client sent it, with only `/./`
removed, while the backend resolved the path differently, or `combine()` in `DispatchingInterceptor`
did. `/x/../admin` was routed to a catch-all API and still reached `/admin` on the backend, skipping
every plugin of the API for `/admin`. The same disagreement came in several variants:
- percent-encoded characters: `/%61dmin`, `/x/%2e%2e/admin`
- the absolute-form: `GET http://host/admin`
- request targets that aren't a path: `admin`, `x:/admin`
- path parameters: `/api;x/admin`, `/x/..;/admin`
- duplicate slashes: `/api//admin`, and `//x/admin`, which `DispatchingInterceptor` parsed as the
  host `x`
- backslashes: `/api\admin`, which some servers treat as `/api/admin`

A `CONNECT` request skipped every plugin in another way. An API without a target, or with a target
URL that has no path, answered it with `200` and opened a tunnel to the host and port in the request
target. The requests sent through the tunnel never passed routing or a flow, and the tunnel could
reach any host Membrane can reach.

Three parties look at the path:
- **routing** decides which API gets the request
- **the flow** is every plugin: `request.uri` and `path` in expressions, `rewriter`, `openapi`,
  scripts
- **the backend** gets the forwarded request

The bug class is any disagreement between routing and the backend. A disagreement between routing
and the flow is the same class, one level down.

### Decision

The `RuleMatchingInterceptor` canonicalizes the request target once, before an API is selected, and
writes the result back to the request, so that routing, the flow and the backend see the same path:

- An absolute-form target is reduced to origin-form (`http://host/admin?x` → `/admin?x`). A forward
  proxy (`proxy`) gets the absolute URI back.
- Percent-encoded unreserved characters are decoded (RFC 3986 6.2.2.2). Reserved and other
  characters stay encoded (`%2F`, `%3B`, `%25`, `%3F`), because decoding them would change the
  meaning of the path.
- Dot-segments are resolved (RFC 3986 6.2.2.3), including ones that were percent-encoded.
- The query is left untouched. The target as the client sent it stays available from
  `Exchange.getOriginalRelativeURI()`.

These requests are rejected with `400` (problem type `invalid-path`) before the flow of an API runs:

- **A malformed percent-escape in the path** (`/%zz`, `/%6%31dmin`). Decoding the characters around
  it could create a new escape: `/%6%31dmin` would become `/%61dmin`. The same applies to an
  absolute-form target that can't be parsed.
- **A target that is neither origin-form nor absolute-form** (`admin`, `x:/admin`, `GET *`). Such
  targets skipped canonicalization, but `DispatchingInterceptor` still extracted `/admin` from them.
  Two forms are still accepted: the authority-form for `CONNECT` to a forward proxy, and `*` for
  `OPTIONS`.
- **A `CONNECT` that isn't routed to a forward proxy** (`proxy`), whatever its target. RFC 9110
  (9.3.6) intends `CONNECT` for proxies, and a tunnel needs an explicit opt-in, like the WebSocket
  upgrade, which only happens with the `webSocket` plugin. A STOMP proxy still gets the `CONNECT`
  frame of STOMP.
- **The two path-parameter sequences that Jakarta Servlet 6.0 (3.5.2) requires a container to
  reject:**
  - a dot-segment with parameters (`/x/..;/admin`)
  - an empty segment with parameters that isn't the last segment (`/;x/admin`)
- **A backslash in the path** (`/api\admin`), also in an absolute-form target. A backslash in the
  query is accepted, since browsers send it unencoded there. `%5C` is accepted and kept as data,
  like `%2F`.
- **A fragment** (`/orders/5#x`), also in an absolute-form target. RFC 9112 (3.2) doesn't allow one
  in a request target. `DispatchingInterceptor` doesn't forward it, so the backend would get another
  path than the one that was routed. `%23` is accepted and kept as data.

Forward proxies are exempt from the last three.

**Path parameters and duplicate slashes are ignored for routing but kept in the request.**
`RuleManager` and `APIProxyKey` match the `path` of an API and OpenAPI server base paths against
`URIUtil.toRoutingPath(uri)`, which removes the parameters of each segment and merges `//`. Servlet
containers map requests the same way. The request URI keeps `;...` and `//`, so the flow sees them
and they are forwarded unchanged.

### Why `;` and `//` aren't canonicalized in the request

These options were considered:

| Option | `;...` | `//` | What breaks |
|---|---|---|---|
| **K (chosen):** ignore for routing, keep in the request | kept | kept | Nothing, but path checks in the flow can be dodged (see Consequences) |
| A: merge `//`, reject `;` | 400 | merged | `;jsessionid`, matrix parameters |
| B: reject both, like Spring Security's `StrictHttpFirewall` | 400 | 400 | As A, plus clients that send `//` by accident |
| C: remove `;`, merge `//` in the request | removed | merged | Matrix parameters and jsessionid are silently lost before the backend |

A, B and C would give all three parties one path, but each of them removes or rejects `;` before the
flow sees it. That breaks the users of `;`:
- **OpenAPI** describes path parameters with `style: matrix` (`/users/;id=5`), so the `openapi`
  plugin needs `;` in the path.
- **Backends** use matrix parameters (JAX-RS `@MatrixParam`, Spring `@MatrixVariable`) and servlet
  URL rewriting (`;jsessionid`).

K is also what the servlet world does. Servlet 6.0 and Spring's `PathPattern` match without path
parameters, keep them for the application, and reject only the ambiguous sequences listed above.

`//` is handled like `;`: routing treats it as a servlet container would, and the request keeps it.
Merging `//` in the request would also change the meaning of an empty segment used as data
(`/items//details`).

### Why a backslash is rejected, not corrected

A raw `\` carries no meaning that the flow or the backend would need: RFC 3986 doesn't allow it in a
URI, and browsers turn it into `/` before they send a path (WHATWG URL). These options were
considered:

| Option | `/api\admin` | What breaks |
|---|---|---|
| Ignore for routing, keep in the request (like `;`) | routed as `/api/admin`, the flow sees `\` | Nothing, but path checks in the flow can be dodged again |
| Change to `/` in the request | `/api/admin` everywhere | A backend that treats `\` as data (`DOMAIN\user`) silently gets another path |
| **Reject (chosen)** | `400` | Clients that send a raw `\` have to send `%5C` |

- **RFC 9112 (3.2)** says a recipient of an invalid request-line should answer `400` or redirect,
  and "SHOULD NOT attempt to autocorrect and then process the request without a redirect, since the
  invalid request-line might be deliberately crafted to bypass security filters along the request
  chain." That rules out changing it to `/`.
- **Jakarta Servlet 6.0 (3.5.2), Tomcat, Jetty 12 and Spring Security's `StrictHttpFirewall`**
  reject a backslash by default. Tomcat turns it into `/` only with `allowBackslash=true`. None of
  the products surveyed ignores it only for routing.

**`%5C` is kept as data.** Servlet 6.0, Tomcat and Spring Security reject it by default as well,
together with `%2F`. But it is valid syntax, legitimate as data, and rejecting it is a breaking
change no RFC requires: Traefik made it a `400` in 3.6.4 and reverted that in 3.6.7. Before, Membrane
forwarded a raw `\` as `%5C` anyway (`uriFactory` `autoEscapeBackslashes`), so a client that switches
to `%5C` gets the same result as before.

### Consequences

- An API can no longer be dodged with `..`, percent-encoded characters, the absolute-form, a target
  that isn't a path, `;...`, `//`, a raw `\` or a `CONNECT` tunnel.
- **The flow sees a canonical path, except for `;...` and `//`.**
  - A path check in the flow can still be dodged with them. `if` with
    `test: path.startsWith('/api/admin')` is false for `/api;x/admin` and `/api//admin`, but a
    servlet container or a slash-merging backend serves both as `/api/admin`.
  - Envoy had the same flaw (CVE-2026-73553): the router removed path parameters, but RBAC matched
    the path as sent.
  - Access control by path therefore belongs in the `path` of an API, and the release notes say so.
    `path` in expressions is the same value as `request.uri`.
- **Plugins that decide what a request is from its path must use the routing form.** Known gaps,
  each a follow-up:
  - **`openapi`:**
    - `OpenAPIInterceptor.getMatchingBasePath` checks the request URI, so `;...` or `//` in or
      before the server base path gets a 404. That fails closed.
    - The validator doesn't support `style: matrix` yet.
    - A matrix parameter that isn't the last segment (`/users/;id=5/orders`) is one of the
      sequences Servlet 6.0 rejects, so that needs a decision there.
  - **`rewriter`:** mappings are regular expressions over the request URI, so they don't apply to
    `/api;x/...` or `/api//...`.
  - **Expressions:** add a routing-form path variable for `test:`, so path checks see what routing
    saw.
  - **API docs:** `//api-docs` is routed to the API but not served.
- **The empty-segment rule (`/;x/admin`) is no longer needed for routing,** since `toRoutingPath`
  merges slashes. It stays because Servlet 6.0 requires it.
- **`DispatchingInterceptor` keeps its handling of a leading `//`.** Such a path can still reach it
  after routing, e.g. from a `rewriter` mapping `^/api(.*)` → `/$1`. It parses the path behind a
  dummy authority, and adds a `/.` prefix before `combine()`, so `//x/admin` is never taken as the
  host `x`.
- A first line that isn't an HTTP request line is parsed as STOMP. Unless it's a `CONNECT` frame for
  a STOMP proxy, it now gets `400` instead of `404`.
- A `CONNECT` to an API gets `400`. Before, depending on the target of the API, it opened a tunnel or
  failed with `500` or `502`.
- A client that sends a raw `\` in the path gets `400`. Before, it was forwarded as `%5C`.
- A client that sends a raw `#` gets `400`. Before, the request was forwarded without the fragment.
- **Not covered,** because the outcome depends on the backend:
  - case-insensitive matching (`/Admin`)
  - backends that decode `%2F`, `%5C` or `%25` before mapping, e.g. Tomcat with
    `allowBackslash=true` for `%5C`. An option to reject `%2F` and `%5C`, as
    Servlet 6.0 does and like Envoy's `path_with_escaped_slashes_action`, is a follow-up.
- `URIUtil.normalizeSingleDot` is removed in favor of `URIUtil.normalizeRequestTarget`.

## ADR-011 XML Encryption: Hand-Rolled, and a Narrow Algorithm Set

Status: ACCEPTED
Date: 2026-09-10
Amended: 2026-09-11 — the algorithm set was widened with AES-CBC and RSA-1.5 for legacy peers. As
originally accepted it read "AES-128/256-GCM … RSA-OAEP … Nothing else, in either direction", and
pre-authorised an outbound-only legacy algorithm "without ever widening what is accepted inbound".
Inbound is now widenable too, but only through an explicit list that is empty by default; see
"The legacy algorithms, and why the two directions are decided separately".

### Context

ADR-006 built the `wsSecurity` grammar with XML Encryption in mind but left it unimplemented, and
left one question explicitly open: whether the implementation would be hand-rolled or library-backed.
That is why its processor SPI is defined over a shared `org.w3c.dom.Document` and forbids JSR-105
types on `@MCElement` classes — so the choice could be made later without touching the grammar.

This ADR settles it, and records the two decisions that shape what the feature can interoperate with.

### Decision

- **Hand-rolled on the JDK.** `secure/encrypt` and `validate/decrypt` are implemented with plain JCA
  (`Cipher`) and DOM. No new dependency.
- **AES-128/256-GCM** for content encryption, **RSA-OAEP with SHA-256 and MGF1-SHA-256** for key
  transport. These are the defaults and the recommendation.
- **AES-128/192/256-CBC** and **RSA-1.5** are additionally available for peers that support nothing
  else — outbound by naming the URI on `encrypt`, inbound only behind `decrypt`'s
  `allowedLegacyAlgorithms`, which is empty by default. Every legacy choice logs a warning at startup.

### Why hand-rolled

The JDK has no XML Encryption API — there is no `javax.xml.crypto.enc` counterpart to the JSR-105
`javax.xml.crypto.dsig` that `signature` already uses. The realistic alternative was Apache Santuario
(`xmlsec`), which is not in the reactor, not present transitively, and not in a typical local
repository, so it would have been a genuinely new runtime dependency on `core`.

What is actually needed is small and, crucially, *not* the part of XML security that is hard: there is
no canonicalization and no transform chain in encryption. Serialize a subtree, encrypt it, base64 it.
The one real difficulty is namespace fixup — the plaintext leaves a document where its prefixes are
declared on ancestors and must arrive able to stand alone — and that is solved the way Santuario
solves it, by injecting the in-scope declarations on the way out and parsing inside a
namespace-carrying wrapper on the way back.

The grammar was unaffected, which is the constraint ADR-006 imposed and evidence it was the right one.

### The legacy algorithms, and why the two directions are decided separately

Both legacy families are padding-oracle-shaped, and a gateway that decrypts is precisely the oracle
they need:

- XML Encryption's **AES-CBC** modes carry no authentication tag. That is the Jager–Somorovsky
  backwards-compatibility attack.
- **RSA-1.5** key transport is Bleichenbacher's.

They are nevertheless supported, because the alternative is not "peers upgrade" but "this gateway
cannot be put in front of them at all": AES-CBC + RSA-1.5 is still what older WSS4J/CXF and
.NET/WCF configurations offer, and those configurations are frequently not ours to change.

The two directions are separate decisions, and that is the whole of the design here:

- **Outbound**, choosing the algorithm *is* the opt-in — `dataEncryptionAlgorithm` and
  `keyTransportAlgorithm` name a URI, and nothing else is needed. This extends ADR-006's
  "accepted algorithms are stricter than produced ones" rather than contradicting it.
- **Inbound**, `decrypt` has `allowedLegacyAlgorithms`, default empty. It is deliberately *not*
  implied by what `encrypt` emits, because the exposure runs the other way: emitting AES-CBC exposes
  the recipient, accepting it exposes *this gateway*, to whoever can reach the endpoint. A peer must
  never be able to pick the weak algorithm unilaterally, which is what widening the inbound set
  without an explicit exception would allow.

An enum list names individual legacy exceptions: `aes128_cbc`, `aes192_cbc`, `aes256_cbc`,
and `rsa_1_5`. Only explicitly listed algorithms are added to the modern defaults. Unknown values
are rejected during configuration parsing. This lets a peer use one CBC algorithm without also
permitting other CBC key sizes or RSA-1.5. The list belongs to `validate/decrypt`; it does not
change signature validation or outbound choices. Each enabled exception logs a startup warning.

`allowedLegacyAlgorithms` can widen the data encryption and key transport sets independently.
The `ds:DigestMethod` and `xenc11:MGF` checks stay
fixed either way, because they are a different question: the modern `xenc11#rsa-oaep` URI exists so
that the mask generation function is stated separately, so a peer sending it with `mgf1sha1` inside
has downgraded the algorithm it just claimed — that is not backwards compatibility. A peer that
genuinely cannot do OAEP asks for `rsa-1_5`, where neither element appears at all (and `decrypt`
therefore does not require them, while `encrypt` emits the `EncryptionMethod` childless, as WSS4J
does).

Two implementation facts that are easy to get wrong and were settled empirically:

- **CBC uses `ISO10126Padding` in both directions.** XML Encryption defines the final octet as the
  pad length and leaves the preceding pad octets arbitrary; `ISO10126Padding` writes exactly that,
  which is what Santuario/WSS4J emit, and its unpadding reads only the final octet — so it also
  accepts PKCS#7-padded ciphertext. `PKCS5Padding` is the natural-looking choice and is wrong on the
  inbound side: it additionally requires every pad octet to equal the length and therefore rejects
  conforming peers.
- **A failed RSA-1.5 unwrap does not throw.** Bleichenbacher's attack is built on distinguishing a
  well-formed PKCS#1 padding from a malformed one, so `validate/decrypt` answers a failed unwrap —
  and an unwrapped key of the wrong length, which is the same information — with a random key of the
  length the data algorithm requires, and carries on. The content decryption then fails as it would
  for any wrong key. This is RFC 3218's countermeasure, and it is what makes accepting the algorithm
  defensible at all. OAEP keeps the plain throw; it is not a Bleichenbacher oracle.

The fault for a refused algorithm is still `wsse:UnsupportedAlgorithm`, and because ADR-006 keeps
fault text non-specific, the refusal is also logged at `info` naming the algorithm and the exception list —
otherwise an operator has no way to learn why a peer is being turned away.

### An unvalidated header is not forwarded — with one addition

ADR-006 established that the header this element owns is consumed at the group boundary, and that
`wsu:Timestamp` is the sole survivor because it asserts nothing on its own. `xenc:EncryptedKey` is now
a second survivor, and the rule is restated as: **the children that assert nothing on their own are
retained; the ones that assert identity or authorization are dropped.**

An `xenc:EncryptedKey` asserts no identity and grants no authorization. It is key material addressed
to a named recipient, and if that recipient is a backend rather than this gateway, it cannot be acted
on here at all. Meanwhile the `xenc:EncryptedData` it unlocks sits in the *body*, which this element
never touches and which survives regardless — so dropping the key while forwarding the ciphertext
turns a valid message into one nobody downstream can ever read.

It is therefore retained only while such ciphertext is still present, which makes the rule
self-limiting: once a `validate/decrypt` has run, nothing is encrypted any more and the spent key is
dropped like any other child. This applies to both paths — no `validate` list at all, and a `validate`
list that happens to contain no `decrypt` — since both previously destroyed the key.

A header `xenc:EncryptedData` — an element-encrypted token — is retained too, but strictly *because*
the key is: it is one of the things that key unlocks, and dropping it would strand the
`xenc:DataReference` naming it. Never on its own. Letting ciphertext be its own reason to survive
would forward an unreadable claim forever, with nothing left that could ever drop it.

This is a compatibility accommodation for senders that emit a single header with no `actor`, which is
most stacks' default. A sender that targets each header at the role meant to process it never reaches
this path, because ADR-006 already passes other actors' headers through untouched — and that, not
retention, is the correct fix for a multi-hop confidentiality topology.

Retention has one consequence worth naming: a `wsSecurity` element that retains an inbound key *and*
runs a `secure/encrypt` emits a header with two `xenc:EncryptedKey` elements, one per recipient.
That is legal XML Encryption, and `validate/decrypt` deliberately refuses it (see below) rather than
searching the header for the key it can open. Encrypting for two recipients at once is not a
confidentiality topology this element models; addressing each header at its `actor` is.

### Ordering stays the sender's choice

ADR-006 refuses to fix sign-before-encrypt or encrypt-before-sign, and that is unchanged: the list
order is the processing order, and the receiver mirrors whatever the sender did. Two things are now
decidable at configuration time, and neither forbids a legal ordering:

- A `signature` referencing something a later part creates (now including `ENCRYPTED_KEY`) is an
  error, as it already was for `TIMESTAMP` and `USERNAME_TOKEN`. The same check was extended to
  `encrypt`, which had the identical gap.
- A `signature` referencing an element an *earlier* `encrypt` replaced outright (`type: ELEMENT`) is
  an error, because there is nothing left there to sign. Scoped to `ELEMENT` only — `CONTENT` leaves
  the element and its `wsu:Id` in place, which is exactly what keeps sign-then-encrypt of the body
  working.

A receiver whose `validate` list mirrors the wrong order gets `wsse:FailedCheck` and nothing more
specific, on either side: ADR-006 keeps WS-Security fault text non-specific so it cannot serve as an
oracle, and the receiver cannot tell "you signed and encrypted in the other order" from "the
signature is simply wrong" anyway.

### Consequences

- `wsSecurity`'s `keystore` and `truststore` change meaning. Encryption inverts the signing roles:
  `encrypt` resolves the recipient's certificate in the **truststore** (via `recipientAlias`), and
  `decrypt` uses the **keystore** private key. The truststore is consequently no longer only a set of
  CA trust anchors but also a store of peer certificates.
- `recipientAlias` is required, with no "first alias" fallback: choosing a certificate automatically
  would mean encrypting the message for whichever recipient happened to sort first.
- `validate/decrypt` accepts one `xenc:EncryptedKey` per message and refuses a header carrying
  several, rather than trying each against its private key. A multi-recipient message is a sender
  that addressed no header at any `actor`; see the retention note above.
- `validate/decrypt` requires an `xenc:EncryptedKey`, so configuring it already refuses a message
  that arrived in the clear. `requiredReferences` adds *which* elements had to arrive encrypted:
  without it, a peer that encrypted one trivial element and left the rest readable passes. It is the
  confidentiality counterpart of `validate/signature`'s wrapping defence, and a `CONTENT` reference
  requires everything inside the element to be ciphertext — one encrypted child next to a readable
  sibling does not satisfy it.
- The two reference types are consequently checked at different moments. A `CONTENT` requirement is
  checked before anything is decrypted, because afterwards the content is plaintext and how it
  arrived is unanswerable. An `ELEMENT` requirement has to be checked *after*, because element
  encryption replaced the target with an `xenc:EncryptedData` and there is nothing for the reference
  to resolve to until it has been decrypted; what would otherwise be lost is carried forward as the
  set of elements an `ELEMENT` decryption produced, so a target sent in the clear still fails.
- Nested (super-)encryption is not supported: any `xenc:EncryptedData` still present after every
  `xenc:DataReference` has been processed is a fault. That both bounds the work an attacker can ask
  for and stops unreferenced ciphertext reaching the backend uninspected.
- A gateway that sits between a legacy peer and a modern one translates between the two algorithm
  sets for free, because the inbound and outbound algorithms are independent: `validate/decrypt`
  with `allowedLegacyAlgorithms` on one side and a default `secure/encrypt` on the other upgrades the
  message in passing. That is the shape this support is meant to have — the legacy algorithm stays
  on the one hop that requires it, rather than propagating through the whole topology.

## ADR-010 Default for `uriFactory`'s `allowIllegalCharacters`

Status: FOR DISCUSSION
Date: 2026-08-11

### Context

`URIFactory.allowIllegalCharacters` (`core/.../util/URIFactory.java`) controls whether Membrane
enforces RFC 3986 character rules on incoming request URIs. With the default (`false`), a path or
query containing an off-spec character (e.g. `{`, `}`, an unencoded backslash after
`autoEscapeBackslashes` fails to help, or other characters some backends tolerate) is rejected with
a 400 Problem Details response before it ever reaches a route (`DispatchingInterceptor`, see
`IllegalCharactersInURLTest`).

This is deliberate hardening: off-spec characters are exactly the kind of thing that produces
parsing disagreements between Membrane and a backend (request-smuggling-adjacent ambiguity), so
rejecting them by default is the safer posture. In practice this also means the *first* time
someone points Membrane at a real-world backend that emits or expects such URLs (the `URI` class's
own comment cites "some Microsoft products"), or replays a captured request during a quickstart or
PoC, they hit an opaque 400 with no visible knob unless they already know `uriFactory` exists and
go find it in the docs.

### Options

1. **Keep the default `false` (status quo).** Safe by default; the cost is a support/onboarding
   speed bump for anyone whose first request happens to contain an off-spec character.
2. **Flip the default to `true`.** Removes that speed bump entirely — no configuration needed to
   get an experiment or a real-world backend past this check. Trades away a hardening measure
   that is on by default for every Membrane instance today, including ones that never got a
   chance to opt in deliberately.
3. **Keep the default `false`, but make the rejection's fix obvious.** E.g. have the 400 Problem
   Details response's `detail` field name `uriFactory`/`allowIllegalCharacters` directly, so the
   obstacle is discoverable in the same second it's hit, without touching the default.

### Decision

Not yet made. Recorded here because option 2 was proposed to reduce onboarding friction, but it
changes a security-relevant default for every deployment, not just quickstart/PoC ones — Membrane
has no separate "quickstart mode" today to scope it to. That tradeoff needs a deliberate call, not
a default flip made for convenience during trials.

### Consequences (if option 2 is chosen)

- Every Membrane instance would accept off-spec URI characters unless an operator explicitly
  locks it down again — the inverse of today, where accepting them is the opt-in.
- Removes one specific defense against parsing-discrepancy attacks between Membrane and backends
  for all users, not just the ones experimenting. Existing deployments that never touched
  `uriFactory` and relied on the default would silently become more permissive on upgrade.
- Would need a release note and a migration path (e.g. document how to restore strict parsing)
  since it is a behavior change with security relevance, not a bugfix.
- Does not by itself fix discoverability for *other* onboarding obstacles — only this one.
- Some existing deployments would fail to *start*, not just parse more permissively: `<call>` is
  rejected outright when `allowIllegalCharacters` is enabled (`CallInterceptor.init()`,
  `core/.../interceptor/flow/CallInterceptor.java`), and a `<target>` whose URL contains a
  `${...}` template marker is rejected too (`Target.init()`, `core/.../proxies/Target.java`).
  Both throw `ConfigurationException`. Unlike the silent permissiveness above, this is a hard
  startup failure for any configuration using those features.
- Assumption: ADR-010 is about the *default* only, so it would change behavior for deployments
  that never opted in. If its scope is URI parsing alone, then reconciling `<call>` and URL
  templates with `allowIllegalCharacters` is explicitly out of scope here and needs its own
  decision — but it still gates option 2, since the default cannot be flipped while those two
  features refuse to run with the flag on.

## ADR-009 PasswordDigest Support for wsSecurity UsernameToken Validation

Status: PROPOSED
Date: 2026-08-08

### Context

`validate/usernameToken` (`UsernameTokenValidatePart`) now authenticates
callers through a pluggable `UserDataProvider`, the same abstraction
`basicAuthentication` uses (static list, htpasswd, JDBC, LDAP, ...). That
covers `wsse:UsernameToken` with a `PasswordText` password, including hashed
storage (bcrypt/crypt(3)/argon2id), because the provider only ever needs to
compare a client-supplied plaintext candidate against a stored value.

`PasswordDigest` cannot be checked that way. The digest a client sends is
`Base64(SHA1(nonce + created + password))` — verifying it means recomputing
the same digest, which requires the literal plaintext password on the
gateway's side. `UserDataProvider.verify(Map)` is a yes/no check (plus
returned attributes on success); it never exposes the stored password back
to the caller, by design — and for hashed storage the plaintext is not
recoverable at all, regardless of the interface.

So digest support and "pluggable, hash-friendly" storage are in tension:
digest can only ever work against a source of recoverable plaintext
passwords, not arbitrary providers.

### Options

1. **Do not support PasswordDigest.** Reject it, document it as unsupported.
   Simplest, keeps `UserDataProvider` untouched, but leaves an interoperability
   gap for peers that only offer digest.
2. **Add a plaintext-lookup method to `UserDataProvider`** (e.g.
   `lookupPassword(username)` returning the stored value if recoverable, empty
   otherwise). Digest verification uses it when available. Only providers
   backed by recoverable plaintext (e.g. `staticUserDataProvider` configured
   without a hash, a JDBC column storing plaintext) can serve it; hashed
   entries and LDAP (which never returns a password) answer "unavailable" and
   digest fails closed for those users. Widens the `UserDataProvider` contract
   for a WS-Security-specific need that most implementations can't satisfy.
3. **A separate, narrower interface just for digest-capable lookups**, only
   implemented by providers that genuinely hold recoverable plaintext, kept
   out of the general `UserDataProvider` contract. Avoids polluting the main
   interface but adds a second SPI to document and wire up for one feature.

### Decision

Not yet made — this ADR records the tradeoff for discussion. Current
implementation ships option 1 (reject and log); `UsernameTokenValidatePart`
rejects `PasswordDigest` tokens at `info` level and documents the limitation.

### Consequences

- WS-Security peers that only send `PasswordDigest` cannot authenticate
  against this interceptor until a decision above is made and implemented.
- Whichever of options 2/3 is chosen later, it only ever helps providers with
  recoverable plaintext; hashed-password stores stay incompatible with
  digest by construction, not by a gap in Membrane's implementation.

## ADR-008 Character Encoding of Inbound XML

Status: FOR DISCUSSION
Date: 2026-08-08

### Context

Deciding which charset an inbound XML body is in has three answers in Membrane today, depending on
which code path reaches the body first:

| Path | What decides the charset | Ignores |
|---|---|---|
| `XmlDomBody.documentOf` — hands the parser a byte stream | BOM, then the `encoding=` declaration, else UTF-8 | the `Content-Type` `charset` |
| `XMLUtil.getInputSource` — wraps the body in `new InputStreamReader(...)` with no charset | `Charset.defaultCharset()` | both the header **and** the declaration |
| `Message.getBodyAsStringDecoded` | the `Content-Type` `charset`, else UTF-8 (`TextUtil.getCharset`) | the declaration |

RFC 7303 §3.1/§8.5 is unambiguous for `application/xml` and `text/xml`: when the `charset` parameter
is present it is authoritative and overrides the internal declaration. None of the three paths
implements that.

The second row is a defect on its own terms, independent of RFC 7303. Handing a parser a `Reader`
means the XML declaration can no longer be honoured — the XML specification says an encoding
declaration is ignored on a character stream, because by then the decoding has already happened. So
`XPathExchangeExpression` and everything else built on `getInputSource` decodes by JVM default
charset. Since JEP 400 that is UTF-8 unless `-Dfile.encoding` says otherwise, which is why this has
not been noticed; a body that correctly declares `ISO-8859-1` is nonetheless misdecoded today, and the
behaviour is platform- and flag-dependent, which no decoding rule should be.

Membrane's *outbound* side already assumes RFC 7303 precedence. `XmlDomBody.correctContentTypeCharset`
rewrites the `charset` parameter to match the bytes it just wrote, precisely because a parameter that
says something else makes a receiver misdecode — and makes a receiving WS-Security stack digest bytes
other than the ones that were signed. Inbound and outbound therefore disagree with each other.

For SOAP specifically, header precedence is also what the stacks on the other end of the wire do:
CXF takes the encoding from the `Content-Type`.

This is an interoperability and correctness problem, not a vulnerability. A misdecode changes the
characters that canonicalization sees, so a signature over the affected content fails to verify —
loudly, rather than being accepted as something it is not.

### Decision

- **RFC 7303 precedence is the rule for inbound XML:** the `Content-Type` `charset` when present,
  otherwise the BOM or `encoding=` declaration, otherwise UTF-8. One rule, all XML entry points.
- **It lives in one place.** The resolution belongs in a single helper that every XML entry point uses
  (`XMLUtil.getInputSource` and `XmlDomBody` being the two that matter), rather than each parse site
  deciding for itself. The three-way split above is what happens otherwise.
- **No `Reader` without an explicit charset, ever.** Where the declaration is to be honoured, the
  parser gets bytes; where the header wins, the charset is passed explicitly. `new
  InputStreamReader(stream)` in XML handling is a defect, not a shortcut.
- **No per-API override is added.** There is no evidence yet that anyone needs to opt out, and a
  configuration switch on message decoding would be a lasting cost; revisit if a real deployment
  produces one.

### Consequences

- A body whose header and declaration disagree changes behaviour. That is the point of the change, but
  it is a behaviour change on a path with no obvious symptom, so it belongs in a minor release with a
  release note rather than a patch.
- Membrane now trusts the sender's `charset` over the sender's declaration. Where an intermediary
  stamps a blanket `charset=utf-8` onto traffic that is really ISO-8859-1 with a correct declaration,
  this makes Membrane misdecode a body that previously parsed. RFC 7303 says the header wins, and CXF
  agrees, so conforming is the right default — but the failure mode moves, it does not vanish.
- Bodies that declare an encoding other than UTF-8 and carry no `charset` parameter start decoding
  correctly on the two `getInputSource` callers, where they are currently decoded by JVM default:
  `XPathExchangeExpression` (every `xpath` in a configuration) and `CommonBuiltInFunctions`. The
  `xpath` references inside `wsSecurity` are not among them — those evaluate against the `Document`
  `XmlDomBody` already parsed, so they follow the byte path and change only through the
  header-precedence half of this decision.
- `XmlDomBody`'s outbound correction stays as it is: it is the mirror of this decision, and the two now
  agree.
- Applies to XML only. JSON has its own rules (RFC 8259: UTF-8, no `charset` parameter) and is not in
  scope.

## ADR-007 No XML Nesting-Depth Limit in XML Processing

Status: PROPOSED
Date: 2026-08-07

### Context

A deeply nested XML document is a resource-exhaustion vector against any *recursive* consumer of the
parsed tree. Membrane has several: the identity `Transformer` that re-serializes a DOM
(`XmlDomBody.serialize`), the JSR-105 XML Signature implementation behind `wsSecurity`, XSLT, and
until recently a recursive DOM walk in `WsSecurityXmlUtil`. The failure mode is worse than a rejected
message: nesting overflows the JVM stack, and `StackOverflowError` is an `Error`, so it escapes the
`catch (Exception ...)` blocks that turn a bad message into a clean error response.

Nothing in Membrane caps depth today. `HardenedXmlParser` does not set `jdk.xml.maxElementDepth`, and
`FEATURE_SECURE_PROCESSING` does not set it either — the JAXP default is `0`, i.e. unlimited — so a
hostile document reaches a DOM unimpeded. The obvious reflex is to set that property, either on the
hardened parser or as a JVM-wide system property next to the entity limits already in
`start_router.sh`.

That reflex is wrong for a gateway. Membrane does not own the XML it forwards. A depth that is
absurd for one API is ordinary for another: industry schemas nest far deeper than hand-written
payloads, and the limit that makes an attack impossible is well above any value that would catch one
cheaply. A global limit therefore buys little and silently breaks legitimate traffic, on a code path
where the only symptom is a rejected message with no obvious cause.

### Decision

- **No nesting-depth limit is applied in XML processing, and none is set globally.** Neither
  `HardenedXmlParser` nor any launcher script sets `jdk.xml.maxElementDepth`. XML handling stays
  agnostic about how deep the documents it forwards are.
- Code that walks a parsed document is responsible for not recursing over attacker-controlled depth.
  `WsSecurityXmlUtil.forEachDescendantElement` is iterative for this reason, and new traversals
  should be too. This is the part Membrane can guarantee without knowing anything about the payload.
- A user who needs a depth limit configures one, per API, where the cost is theirs to judge:
  - `xmlProtection` with `maxDepth` — the natural place, since it already screens XML in a streaming
    StAX loop and so rejects before any DOM is built. The attribute does not exist yet; see
    [#3127](https://github.com/membrane/api-gateway/issues/3127).
  - `limit` with `maxBodyLength`, which bounds depth indirectly: nesting costs bytes, so a body cap
    caps depth. Coarser, but available today and useful whatever the payload format.

### Consequences

- Membrane forwards arbitrarily deep XML by default. That is deliberate: the gateway does not decide
  what is too deep for a backend.
- Until `xmlProtection` gains `maxDepth`, `limit` is the only configurable defense, and it is
  indirect.
- Recursion over a parsed document becomes a review item for XML-handling code, since the parser
  offers no backstop. The comment on `WsSecurityXmlUtil.forEachDescendantElement` records the reason
  at the one place it currently matters.
- The `jdk.xml.*` entity options in `start_router.sh` are a separate mechanism and are untouched by
  this decision. Note they do the opposite of capping: both are set to `0`, which in JAXP means *no
  limit*, so they remove the JDK's default caps. Up to Java 23 only `jdk.xml.totalEntitySizeLimit`
  has one (`jdk.xml.maxGeneralEntitySizeLimit=0` is a no-op there); since Java 24 both default to
  100,000. They also only apply when the shell launcher starts the process, so a WAR or embedded
  deployment does not get them for the XML in messages — see
  [#3128](https://github.com/membrane/api-gateway/issues/3128). Membrane's own XML configuration does
  not depend on them: `ConfigurationDocumentLoader` lifts both limits for that parser only.

## ADR-006 WS-Security Configuration Grammar

Status: ACCEPTED
Date: 2026-08-07

### Context

WS-Security support started as separate flat interceptors: `wsuTimestamp`, `usernameToken`,
`usernameTokenVerifier`, `digitalSignature`, `digitalSignatureVerifier`. XML Encryption and
Decryption were still to come at the time of this decision; they arrived as `encrypt`/`decrypt`
parts in the grammar described here — see ADR-011. Flat siblings duplicate the
keystore/truststore/namespace configuration on every element, cannot validate constraints that span
elements, and leave the lifecycle of the `wsse:Security` header unowned.

Membrane is a gateway, so the common case is not "verify" or "sign" but both on the same message:
validate what the client sent, then re-secure for the backend, and the mirror image on the way
back.

### Decision

- One `wsSecurity` element, usable in both the request and the response flow. Direction is not
  part of its grammar; it comes from the existing `request:` / `response:` flow containers.
- It holds two optional, ordered child lists: `validate` (consume inbound security) and `secure`
  (apply outbound security). The list order is the processing order.
- Order is not hardcoded. WS-SecurityPolicy sanctions both `sp:SignBeforeEncrypting` and
  `sp:EncryptBeforeSigning`, and a receiver must mirror whatever the sender did, so a fixed
  sign-then-encrypt order would make legitimate peers unreachable.
- The element fixes only the group boundary: `validate` runs before `secure`. That boundary is
  where the `wsse:Security` header targeted at this element's actor/role is consumed and removed,
  before `secure` creates a fresh one. Headers targeted at other actors pass through untouched.
- `init()` enforces the constraints that are decidable at configuration time, in place of a fixed
  order — most importantly, in `secure` a part referenced by a later part must appear earlier
  (a `signature` with `by: TIMESTAMP` listed before its `timestamp` is a configuration error,
  not a silently under-covered message).
- The parent owns `actor`/role, `mustUnderstand`, and the shared keyStore/trustStore.
- Splitting into several `wsSecurity` elements stays legal, and is how a body transformation is
  interleaved between validating and re-securing.
- The internal processor SPI is defined over a shared `org.w3c.dom.Document`. JSR-105 types
  (`XMLSignatureFactory`, `KeyInfoFactory`, `Reference`) must not appear on `@MCElement` config
  classes or in the SPI, so the encryption implementation (hand-rolled vs. WSS4J) stays an open
  choice that does not affect the grammar.

### Accepted algorithms are stricter than produced ones

`validate/signature` fixes its accepted algorithms instead of taking whatever the peer chose:
SHA-256 or better for both digest and signature, and canonicalization as the only permitted
`ds:Transform`. `secure/signature` stays configurable and still offers `rsa-sha1`, because a legacy
backend may require it.

The asymmetry is the point. Accepting what we can emit would let any peer downgrade a message to
SHA-1 whatever this gateway signs with. The transform allowlist is not a capability limit but a
correctness one: `Reference.getURI()` says which element a reference names, while the transform chain
decides what was actually digested, so an XPath transform can satisfy a `requiredReferences` check
against `#body-id` while covering none of the body. The JDK's secure validation mode is also enabled
explicitly rather than relied on by default — it is what refuses `file`/`http` reference URIs.

### An unvalidated header is not forwarded

The header targeted at this element's actor is consumed at the group boundary even when there is no
`validate` list. Without that, a `secure`-only element appends its own tokens to the header the peer
sent, and the backend receives the client's `UsernameToken` and signature as if the gateway had
vouched for them.

The `wsu:Timestamp` is the one child that survives: it asserts nothing on its own, and
`secure/signature` may reference it (`by: TIMESTAMP`) to cover a freshness window the message already
carried. Everything else is dropped — an allowlist, since every other child of a `wsse:Security`
header is a claim.

**Amended by ADR-011.** `xenc:EncryptedKey` turned out to be a second child that asserts nothing on
its own, so the retained set is now the two of them, and the rule is stated as "retain what asserts
nothing, drop what asserts identity or authorization". The key is kept only while an
`xenc:EncryptedData` it might unlock is still in the message, because dropping key material while
forwarding the ciphertext would make the message permanently unreadable. See ADR-011 for the full
reasoning, including why this is a compatibility accommodation rather than a change of principle.

### Deviation from ADR-001 (ProblemDetails)

WS-Security failures return a `soap:Fault`, not ProblemDetails. SOAP clients cannot consume
RFC 7807, and the WS-Security specification defines the fault codes to use:

- missing or malformed security header: `wsse:InvalidSecurity`
- a refused algorithm or transform: `wsse:UnsupportedAlgorithm`
- a token kind or `Password` type not processed here: `wsse:UnsupportedSecurityToken`
- failed authentication, bad password or digest, replayed nonce: `wsse:FailedAuthentication`
- signature verification failure, required reference not covered: `wsse:FailedCheck`
- unresolvable or malformed token reference: `wsse:SecurityTokenUnavailable`,
  `wsse:InvalidSecurityToken`

The fault matches the envelope version of the offending message (SOAP 1.1 `faultcode` vs.
SOAP 1.2 `Code`/`Subcode`), and honours the existing production-mode detail suppression.

One exception stays on ProblemDetails: a request body that is not SOAP at all, where no fault
envelope can be produced.

### Consequences

- `timestamp` exists in both lists, like `signature` does: under `secure` it creates a freshness window
  and takes a `ttl`, under `validate` it enforces one and takes a `clockSkew`. The `validate` one is
  what makes a window enforceable without a signature — useful when the channel is authenticated some
  other way — while `signature` with a `TIMESTAMP` required reference is what makes the window
  trustworthy. `SignatureReference.By.USERNAME_TOKEN` exists for the same reason on the credential side:
  the signed-UsernameToken policy is not expressible without it.
- The five flat elements are renamed into `validate` / `secure` list parts. They are unreleased,
  with no tutorials or integration tests, so no deprecation cycle is needed — provided no release
  ships them as public configuration first.
- Message bodies gain a DOM-holding representation (`XmlDomBody`) so the parts share one parsed
  `Document` instead of each interceptor re-parsing and re-serializing. This also removes the
  duplicated `wsu:Id` re-marking, since marking an ID mutates the `Document` itself.
- `writeBack` must stop hardcoding `exc.getRequest()` and act on the message for the current flow;
  SpEL evaluation must follow the actual flow instead of pinning `Flow.REQUEST`.

## ADR-005 Log Levels

Status: PROPOSED
Date: 2026-05-18

## Context

Log events should be logged with an appropriate level.

## Idea

FATAL:
- Meaning: The application cannot continue running. Immediate shutdown or unusable state.

ERROR:
- Meaning: A serious problem occurred, but the server can still run.
- Examples:
  - Unhandled exception during a request
  - Invalid configuration
  - Database cannot be reached

WARN:
- Meaning: Something unexpected or undesirable happened, but processing can continue.
- Examples:
  - Backend service is not available
  - TLS errors with backend service
  - Scripting Error in Groovy, Templates, SpEL

INFO:
- Meaning: Important normal operational events.
- Examples:
  - Startup
  - Shutdown
  - JWT token validation failed
  - Password validation failed
  - JSON, OpenAPI, XML validation failed
  - Connection errors between client and Membrane, e.g. Socket closed
  - Wrong Content-Type for json2xml transformation

DEBUG:
- Meaning: Detailed technical information for troubleshooting.
- Examples:
  - HTTP request and response headers
  - Processing steps

TRACE:
- Meaning: Extremely detailed internal execution flow.
- Examples:
  - Complete dumps of HTTP messages
  - Bytes sent and received
  - Can contain sensitive information (do not use in production!)

Do not Log:
- 404 Not Found



## ADR-004 Logging

Status: PROPOSED
Date: 2026-01-29

## Context

## Idea

- Log at level INFO interesting events like:
  - OpenAPI validation failed
  - ACL failed
  - ...
- Make it easier to explore Membrane and make it work
- Membrane ships with INFO level for development
- Set root level to WARN for production

## ADR-003 Access to beans with Router 

Status: ACCEPTED
Date: 2026-01-29

### Context

- Interceptors and other components need access to infrastructure singletons and other beans.
  - Examples:
    - ExchangeStore
    - URIFactory
    - The Proxy the interceptor belongs to
    - ...
- Currently the router is passed to the interceptors as a parameter.
- Interceptors like request, response, for and manage a list of other interceptors.
- The ProxyAware interface signals that an interceptor is aware of the proxy it belongs to.
  - Somebody has to call setProxy on the interceptor.

### Decision

- We do not use DI to inject beans into interceptors.
- Interceptors get a reference to the router via init(Router router) and ask the router for beans.

## ADR-002 Flow Guarantees

Status: PROPOSED
Date: 2026-01-20

### Decision

- Guarantees for flows:
  - that in a Response-flow there is a response 
  - that in a Request-flow there is a request  
  - No null checks needed in those cases


## ADR-001 ProblemDetails

Status: ACCEPTED

### Decision

- Use ProblemDetails to return error messages to the API caller
- Fields:
  - type, title
  - subtype(s)
    - subtype should be enough to identify error
    - first subtype component must be uncritical for security
      e.g. /security/oauth2/keystore/invalid-alias
  - component
    - Component that caused the error
    - Mandatory
  - detail:
    - For humans easily readable description
    - Used because a log of examples use this field
    - Is also returned in production
  - internal/message:
    - Message from an exception
- Returning a PD is no substitute for logging

### Consequences:

# ADR Discussions

## Make flow a property of exchange 
  - That would support a method like getMessage
  - Flow is more a property of E

## Type of setProperty

- Should it always be String or should it be possible to set other objects?

Agreed!

### Considerations
- Object makes sense to cover more complex use cases
- String makes it easier

### Decision

## proxies.xml

- Take out ASF License

## Logging of data

Should we log data in case of error?

## Exception for Returning Detailed Error Messages

e.g. setHeader should return in not production mode details about the error. But setHeader should not deal with deciding to use XML or JSON for the response.

# Naming

- ..ExampleTest

## More

- WADL remove?
- When error case is known do not log stacktraces

## Internal Proxy?

- <api name=""/> opens port 80 / Do we need internal 

# setHeader returns null

 <setHeader value="headers['unknown'] ...> should set null.

 - Makes handling less easy if it is null


# Other

- Use conventional commits

# Use double brace initialization?

{{}}

See: https://stackoverflow.com/questions/1958636/what-is-double-brace-initialization-in-java

# Initialization

Init first proxies and than their interceptors

Should implementations of init() in subclasses of Interceptor call init() on super? 
- Otherwise so initialization is missing out.
# Internal Property Names

- Should start with "membrane."
- All lowercase
- See: SecuritySchemes

# Keep K8S

# java.net.URI or com.predic8.membrane.core.util.URI ?
- our URI is a 1:1 replacement for the java.net.URI.
- by default, our URI delegates to the java URI
- but: If URIFacteroy is configured this way, our allows special characters. This is required for proxying some 
  Microsoft products.
