# JWT Authentication Tutorial

Learn how to protect an API with JSON Web Tokens (JWT). A client exchanges its
credentials for a short-lived, signed token and then uses that token as a Bearer
token on each request, while the gateway validates the signature, expiry and
audience on every call.

Each step is explained directly in the configuration file, which is also the
Membrane config you run. If possible, use an editor with YAML support such as
Visual Studio Code or IntelliJ IDEA.

The tutorials build on each other, from simple to advanced:

1. [10-JWT-Requesting-Token.md](10-JWT-Requesting-Token.md) — a `curl`-only walkthrough of the
   hosted [Membrane demo](https://www.membrane-api.io/jwt/jwt-api-authentication-authorization-tutorial.html):
   request a token via the OAuth2 Client Credentials flow and use it to call a
   protected API. Nothing to run locally.
2. [20-JWT-Signing.yaml](20-JWT-Signing.yaml) — sign and validate JWTs with the
   jwtSign interceptor, a lightweight alternative to a full OAuth2 token endpoint.
3. [30-JWT-OpenAPI-Scopes.yaml](30-JWT-OpenAPI-Scopes.yaml) — enforce the scopes an
   OpenAPI document requires for each operation against the scopes in the JWT.
4. [40-API-Key-to-JWT.yaml](40-API-Key-to-JWT.yaml) — exchange an API key for a JWT that
   carries the scopes of the key.

## Next Steps

Start with [10-JWT-Requesting-Token.md](10-JWT-Requesting-Token.md), then run
[20-JWT-Signing.yaml](20-JWT-Signing.yaml),
[30-JWT-OpenAPI-Scopes.yaml](30-JWT-OpenAPI-Scopes.yaml) and
[40-API-Key-to-JWT.yaml](40-API-Key-to-JWT.yaml).

For a full OAuth2 setup — an authorization server and a token-validating gateway — see the
[OAuth2 tutorial](../oauth2).

More recipes on membrane-api.io:

- [Secure APIs with JWT and scope validation](https://www.membrane-api.io/recipes/jwt-scope-check.html)
- [Forward a custom claim from a JWT into an HTTP header](https://www.membrane-api.io/recipes/jwt-payload-to-http-header.html)
