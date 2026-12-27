/*
 * Copyright 2025 predic8 GmbH, www.predic8.com
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *    http://www.apache.org/licenses/LICENSE-2.0
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */
package com.predic8.membrane.core.interceptor.jwt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.session.JwtSessionManager;
import com.predic8.membrane.core.util.ConfigurationException;
import com.predic8.membrane.core.util.json.InvalidJsonException;
import org.jetbrains.annotations.NotNull;
import org.jose4j.json.JsonUtil;
import org.jose4j.jwk.RsaJsonWebKey;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.lang.JoseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Objects;

import static com.predic8.membrane.core.exceptions.ProblemDetails.internal;
import static com.predic8.membrane.core.exceptions.ProblemDetails.security;
import static com.predic8.membrane.core.exceptions.ProblemDetails.user;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.util.json.JsonUtil.readJson;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.Locale.ROOT;
import static org.jose4j.jws.AlgorithmIdentifiers.RSA_USING_SHA256;

/**
 * @description Signs the request or response body as a JWT, replacing the body with the compact JWS
 * serialization (or storing it in a property instead, when <code>property</code> is set). The body
 * must be a JSON object; <code>iat</code>, <code>exp</code> and <code>nbf</code> claims are added
 * automatically before signing. Any other request body is rejected with 400, any other response body with 500.
 * <p>See <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/jwt/20-JWT-Signing.yaml">tutorials/jwt/20-JWT-Signing.yaml</a>.</p>
 * @topic 3. Security and Validation
 * @yaml
 * <pre><code>
 * api:
 *   port: 2000
 *   flow:
 *     - template:
 *         contentType: application/json
 *         src: |
 *           {
 *             "sub": "alice",
 *             "aud": "demo-resource"
 *           }
 *     - jwtSign:
 *         property: token
 *         jwk:
 *           location: jwk.json
 * </code></pre>
 */
@MCElement(name = "jwtSign")
public class JwtSignInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(JwtSignInterceptor.class);
    public static final String DEFAULT_PKEY = "wP1ITsKxAWOO03eywdOj73T5Po1OFXZlFgzf1CJaf8D3piuxS0C5JSHTKTO354_r9cg2WyQ3nEqJ6YScV3-NfW8xXbiyMr5Xokzn7YpuB9dtby0veEn4w7JHChH5lV2fwrjH2iL6IIOLrND9D_Dxoc3mmLMaie0mTW9-UHGOunk";

    private JwtSessionManager.Jwk jwk;
    private RsaJsonWebKey rsaJsonWebKey;
    private int expirySeconds = 300;
    private int clockSkewSeconds = 120;

    /**
     * If set the token is written to this exchange property
     */
    private String property;

    public JwtSignInterceptor() {
        name = "jwt sign";
    }

    @Override
    public void init() {
        super.init();
        try {
            var params = JsonUtil.parseJson(jwk.get(router.getResolverMap(), getBeanBaseLocation()));
            if (Objects.equals(params.get("p"), DEFAULT_PKEY)) {
                log.warn("""
                    \n------------------------------------ DEFAULT JWK IN USE! ------------------------------------
                            This key is for demonstration purposes only and UNSAFE for production use.          \s
                    ---------------------------------------------------------------------------------------------""");
            }
            rsaJsonWebKey = new RsaJsonWebKey(params);
        } catch (JoseException e) {
            throw new ConfigurationException("Cannot create RSA JSON Web Key",e);
        } catch (IOException e) {
            throw new ConfigurationException("Cannot parse JWK",e);
        }
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
       return handleInternal(exc, REQUEST);
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        return handleInternal(exc, RESPONSE);
    }

    private Outcome handleInternal(Exchange exc, Flow flow) {
        final JsonNode body;
        try {
            // A body that cannot be read or decoded throws a MessageException, which the FlowController answers.
            body = readJson(exc.getMessage(flow));
        } catch (InvalidJsonException e) {
            return rejectBody(exc, flow, "not valid JSON", e.getMessage());
        }
        if (!(body instanceof ObjectNode claims))
            return rejectBody(exc, flow, describe(body), null);

        try {
            var jwt = createSignature(claims).getCompactSerialization();
            if (property != null) {
                exc.setProperty(property, jwt);
            } else {
                exc.getMessage(flow).setBodyContent(jwt.getBytes(US_ASCII));
            }
            return CONTINUE;
        } catch (Exception e) {
            log.error("Error during attempt to sign JWT payload", e);
            security(router.getConfiguration().isProduction(),getDisplayName())
                    .addSubSee("crypto")
                    .detail("Error during attempt to sign JWT payload.")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return ABORT;
        }
    }

    /**
     * @param found  what the body is instead of a JSON object
     * @param reason details that may quote the body, or null
     */
    private Outcome rejectBody(Exchange exc, Flow flow, String found, String reason) {
        final var request = flow == REQUEST;
        final var detail = "The body of the %s must be a JSON object to be signed, but it is %s."
                .formatted(request ? "request" : "response", found);
        final var escapedReason = escapeControlCharsForLog(reason);
        log.info("{} {}", detail, escapedReason == null ? "" : escapedReason);

        final var production = router.getConfiguration().isProduction();
        final var problem = (request ? user(production, getDisplayName()) : internal(production, getDisplayName()))
                .flow(flow)
                // The client may see what is wrong with its own request; a response error stays hidden.
                .detail(detail, request);
        if (escapedReason != null)
            problem.internal("reason", escapedReason);
        problem.buildAndSetResponse(exc);
        return ABORT;
    }

    private static String describe(JsonNode body) {
        return switch (body.getNodeType()) {
            case MISSING -> "empty";
            case NULL -> "null";
            case ARRAY -> "an array";
            default -> "a " + body.getNodeType().name().toLowerCase(ROOT);
        };
    }

    private @NotNull JsonWebSignature createSignature(ObjectNode claims) {
        var jws = new JsonWebSignature();
        jws.setHeader("typ", "JWT");
        jws.setPayload(prepareJwtPayload(claims));
        jws.setKey(rsaJsonWebKey.getRsaPrivateKey());
        jws.setAlgorithmHeaderValue(RSA_USING_SHA256);
        jws.setKeyIdHeaderValue(rsaJsonWebKey.getKeyId());
        return jws;
    }

    private String prepareJwtPayload(ObjectNode claims) {
        long epoch = System.currentTimeMillis() / 1000;
        claims.put("iat", epoch);
        claims.put("exp", epoch + expirySeconds);
        claims.put("nbf", epoch - clockSkewSeconds);
        return claims.toString();
    }

    public JwtSessionManager.Jwk getJwk() {
        return jwk;
    }

    /**
     * @description The RSA key used to sign the JWT.
     */
    @MCChildElement
    public void setJwk(JwtSessionManager.Jwk jwk) {
        this.jwk = jwk;
    }

    public int getExpirySeconds() {
        return expirySeconds;
    }

    /**
     * @description Time in seconds after which the signed token expires (used to compute the
     * <code>exp</code> claim).
     * @default 300
     */
    @MCAttribute
    public void setExpirySeconds(int expirySeconds) {
        this.expirySeconds = expirySeconds;
    }

    public int getClockSkewSeconds() {
        return clockSkewSeconds;
    }

    /**
     * @description To account for clock skew between systems, the token's validity start (the
     * <code>nbf</code> claim) is backdated from "issued at" by this many seconds.
     * @default 120
     */
    @MCAttribute
    public void setClockSkewSeconds(int clockSkewSeconds) {
        this.clockSkewSeconds = clockSkewSeconds;
    }

    public String getProperty() {
        return property;
    }

    /**
     * @description Name of an exchange property to receive the signed JWT instead of replacing the
     * message body.
     */
    @MCAttribute
    public void setProperty(String property) {
        this.property = property;
    }
}
