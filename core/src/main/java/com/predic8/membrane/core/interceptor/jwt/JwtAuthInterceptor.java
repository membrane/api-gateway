/*
 * Copyright 2021 predic8 GmbH, www.predic8.com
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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.security.JWTSecurityScheme;
import org.jose4j.jwk.RsaJsonWebKey;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.jose4j.jwt.consumer.InvalidJwtSignatureException;
import org.jose4j.jwt.consumer.JwtConsumer;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

import static com.predic8.membrane.core.exceptions.ProblemDetails.security;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static java.util.EnumSet.of;
import static org.apache.commons.text.StringEscapeUtils.escapeHtml4;

/**
 * @description Validates a JWT on requests (signature via JWKS, required exp/sub) and exposes claims in exchange properties ("jwt").
 * <p>See <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/jwt/20-JWT-Signing.yaml">tutorials/jwt/20-JWT-Signing.yaml</a>.</p>
 * @topic 3. Security and Validation
 * @yaml
 * <pre><code>
 *  jwtAuth:
 *    expectedAud: my-audience
 *    expectedIss: https://auth.example.com
 *    expectedTid: 67c859d3-0cd4-4a99-86db-088bed1a9601
 *    jwks: {}
 * </code></pre>
 */
@MCElement(name = "jwtAuth")
public class JwtAuthInterceptor extends AbstractInterceptor {

    public static final String ERROR_JWT_NOT_FOUND = "Could not retrieve JWT.";
    public static final String ERROR_JWT_NOT_FOUND_ID = "retrieving-jwt";
    public static final String ERROR_DECODED_HEADER_NOT_JSON = "JWT header is not valid JSON.";
    public static final String ERROR_DECODED_HEADER_NOT_JSON_ID = "jwt-header-not-json";
    public static final String ERROR_UNKNOWN_KEY = "JWT signed by unknown key.";
    public static final String ERROR_UNKNOWN_KEY_ID = "jwt-signed-by-unknown-key";
    public static final String ERROR_VALIDATION_FAILED = "JWT validation failed.";
    public static final String ERROR_VALIDATION_FAILED_ID = "jwt-validation-failed";
    public static final String ERROR_MALFORMED_COMPACT_SERIALIZATION = "JWTs compact serialization not valid.";
    public static final String ERROR_MALFORMED_COMPACT_SERIALIZATION_ID = "jwt-compact-serialization-not-valid";
    public static final String ERROR_JWT_INVALID_SIGNATURE = "JWT signature is invalid.";

    public static String ERROR_JWT_VALUE_NOT_PRESENT(String key) {
        return "JWT does not contain '" + key + "'";
    }
    public static final String ERROR_JWT_VALUE_NOT_PRESENT_ID = "jwt-payload-entry-missing";
    private static final Logger log = LoggerFactory.getLogger(JwtAuthInterceptor.class);

    JwtRetriever jwtRetriever;
    Jwks jwks;
    String expectedAud;
    String expectedTid;
    String expectedIss;
    String scopesClaim = "scp";


    public JwtAuthInterceptor() {
        name = "jwt checker.";
        setAppliedFlow(of(REQUEST));
    }

    @Override
    public void init() {
        super.init();
        if(jwtRetriever == null)
            jwtRetriever = new HeaderJwtRetriever("Authorization","Bearer");

        jwks.init(router);
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        try {
            var jwt = jwtRetriever.get(exc);
            return handleJwt(exc, jwt);
        } catch (JWTException e) {
            security(router.getConfiguration().isProduction(), "jwt-auth")
                    .detail(e.getMessage())
                    .stacktrace(true)
                    .status(401)
                    .buildAndSetResponse(exc);
            return RETURN;
        } catch (JsonProcessingException e) {
            security(router.getConfiguration().isProduction(), "jwt-auth")
                    .detail(ERROR_DECODED_HEADER_NOT_JSON)
                    .addSubSee(ERROR_DECODED_HEADER_NOT_JSON_ID)
                    .stacktrace(true)
                    .status(401)
                    .buildAndSetResponse(exc);
            return RETURN;
        } catch (InvalidJwtSignatureException e) {
            log.info("JWT signature is invalid.");
            security(router.getConfiguration().isProduction(), "jwt-auth")
                    .detail(ERROR_JWT_INVALID_SIGNATURE)
                    .addSubSee(ERROR_VALIDATION_FAILED_ID)
                    .stacktrace(false)
                    .status(401)
                    .buildAndSetResponse(exc);
            return RETURN;
        }
        catch (InvalidJwtException e) {
            log.info("JWT validation failed: {}", e.getErrorDetails());
            security(router.getConfiguration().isProduction(), "jwt-auth")
                    .detail(ERROR_VALIDATION_FAILED + ": " + e.getMessage())
                    .addSubSee(ERROR_VALIDATION_FAILED_ID)
                    .stacktrace(false)
                    .status(401)
                    .buildAndSetResponse(exc);
            return RETURN;
        } catch (Exception e) {
            log.info("Could not retrieve JWT: {}", e.getMessage());
            security(router.getConfiguration().isProduction(), "jwt-auth")
                    .detail(e.getMessage())
                    .addSubSee(ERROR_JWT_NOT_FOUND_ID)
                    .stacktrace(true)
                    .status(401)
                    .buildAndSetResponse(exc);
            return RETURN;
        }
    }

    public Outcome handleJwt(Exchange exc, String jwt) throws JWTException, JsonProcessingException, InvalidJwtException {
        if (jwt == null) {
            log.info("JWT not found in request.");
            throw new JWTException(ERROR_JWT_NOT_FOUND, ERROR_JWT_NOT_FOUND_ID);
        }

        var decodedJwt = new JsonWebToken(jwt);
        var kid = decodedJwt.getHeader().kid();

        // we could make it possible that every key is checked instead of having the "kid" field mandatory
        // this would then need up to n checks per incoming JWT - could be a performance problem
        var key = jwks.getKeyByKid(kid).orElseThrow(() -> {
            log.info("JWT signed by unknown key: {}", escapeControlCharsForLog(kid));
            return new JWTException(ERROR_UNKNOWN_KEY, ERROR_UNKNOWN_KEY_ID);
        });

        Map<String, Object> jwtClaims = createValidator(key).processToClaims(jwt).getClaimsMap();

        exc.getProperties().put("jwt",jwtClaims);

        new JWTSecurityScheme(jwtClaims, scopesClaim).add(exc);

        return CONTINUE;
    }

    private JwtConsumer createValidator(RsaJsonWebKey key) {
        JwtConsumerBuilder jwtConsumerBuilder = new JwtConsumerBuilder()
                .setRequireExpirationTime()
                .setAllowedClockSkewInSeconds(30)
                .setRequireSubject()
                .setVerificationKey(key.getRsaPublicKey());

        if (acceptAnyAud())
            jwtConsumerBuilder.setSkipDefaultAudienceValidation();
        else {
            if (expectedAud != null && !expectedAud.isEmpty())
                jwtConsumerBuilder
                        .setExpectedAudience(expectedAud);
        }

        if (expectedTid != null && !expectedTid.isEmpty())
            jwtConsumerBuilder
                    .registerValidator(new TidValidator(expectedTid));

        if (expectedIss != null && !expectedIss.isEmpty())
            jwtConsumerBuilder
                    .setExpectedIssuer(expectedIss);

        return jwtConsumerBuilder.build();
    }

    private boolean acceptAnyAud() {
        return expectedAud != null && expectedAud.equals("any!!");
    }

    public JwtRetriever getJwtRetriever() {
        return jwtRetriever;
    }

    @MCChildElement
    public void setJwtRetriever(JwtRetriever jwtRetriever) {
        this.jwtRetriever = jwtRetriever;
    }

    public Jwks getJwks() {
        return jwks;
    }

    @MCChildElement(order = 1)
    public void setJwks(Jwks jwks) {
        this.jwks = jwks;
    }

    public String getExpectedAud() {
        return expectedAud;
    }

    public String getExpectedTid() {
        return expectedTid;
    }

    /**
     * @description
     * <p>Expected audience ('aud') value of the token.</p>
     * <p>Use "any!!" to allow any audience value. This is strongly discouraged.</p>
     */
    @MCAttribute
    public void setExpectedAud(String expectedAud) {
        this.expectedAud = expectedAud;
    }

    /**
     * @description
     * <p>Expected tenant ID ('tid') value of the token.</p>
     * @default not set
     * @example 67c869d3-0cd4-4a99-86db-088bed1a9601
     */
    @MCAttribute
    public void setExpectedTid(String expectedTid) {
        this.expectedTid = expectedTid;
    }

    public String getExpectedIss() {
        return expectedIss;
    }

    /**
     * @description
     * <p>Expected issuer ('iss') value of the token. If set, tokens without an 'iss' claim or with a
     * different issuer are rejected.</p>
     * @default not set
     * @example https://auth.example.com
     */
    @MCAttribute
    public void setExpectedIss(String expectedIss) {
        this.expectedIss = expectedIss;
    }

    public String getScopesClaim() {
        return scopesClaim;
    }

    /**
     * @description
     * <p>Name of the claim that carries the token's scopes, e.g. "scp" (Microsoft Entra ID)
     * or "scope" (RFC 9068). The claim may hold a space separated string or a list of strings.
     * The scopes are used by the OpenAPI security validation.</p>
     * @default scp
     * @example scope
     */
    @MCAttribute
    public void setScopesClaim(String scopesClaim) {
        this.scopesClaim = scopesClaim;
    }

    @Override
    public String getShortDescription() {
        return "Checks for a valid JWT.";
    }

    @Override
    public String getLongDescription() {
        return "Checks for a valid JWT.<br/>" +
                (acceptAnyAud() ?
                        "Accepts any value for the <font style=\"font-family: monospace\">aud</font> field. <b>THIS IS STRONGLY DISCOURAGED!</b><br/>" :
                        "Accepts <font style=\"font-family: monospace\">" + escapeHtml4(expectedAud) + "</font> as valid value for the <font style=\"font-family: monospace\">aud</font> payload entry.<br/>") +
                (jwks != null ? "Validates the JWT signature against " + jwks.getLongDescription() + " ." : "");
    }

}
