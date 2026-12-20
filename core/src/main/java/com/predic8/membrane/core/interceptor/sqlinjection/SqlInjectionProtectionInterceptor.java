/* Copyright 2026 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.interceptor.sqlinjection;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.MessageException;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.sqlinjection.SqlInjectionProtection.Detection;
import com.predic8.membrane.core.interceptor.sqlinjection.SqlInjectionProtection.UninspectableBodyException;
import com.predic8.membrane.core.util.ConfigurationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.predic8.membrane.core.exceptions.ProblemDetails.internal;
import static com.predic8.membrane.core.exceptions.ProblemDetails.security;
import static com.predic8.membrane.core.exceptions.ProblemDetails.user;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.Set.REQUEST_RESPONSE_FLOW;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;

/**
 * @description <p>Detects SQL injection patterns in incoming requests and blocks them before they reach the backend.
 * Inspects query parameters, the request path, form and JSON bodies (and optionally headers) against a set of
 * detection rules transpiled from the OWASP Core Rule Set (CRS) REQUEST-942 SQL-injection rules.</p>
 * <p>The rule set is bundled; no download or configuration is required. The <code>level</code> attribute selects
 * the CRS paranoia level (1 = aggressive, low false positives; 4 = paranoid). Set <code>onDetect</code> to
 * <code>warn</code> to log detections without blocking while tuning a deployment.</p>
 * <p>Requests and responses are both inspected: when reached in the request flow the request is checked, when
 * reached in the response flow the response is checked. Because Membrane can also act as an outbound
 * (egress/forward) gateway, inspecting responses guards untrusted upstreams and stops SQL error fragments
 * leaking back to clients. Scope it to one direction by placing it inside a <code>request</code> or
 * <code>response</code> flow element.</p>
 * <p>Scanning is not free: the message body is read into memory and matched against every active rule.
 * Cost grows with body size and paranoia level. Pair this plugin with a <code>limit</code> plugin placed
 * before it, so oversized bodies are rejected before they are buffered and scanned:</p>
 * <pre><code>
 * - limit:
 *     maxBodyLength: 100000
 * - sqlInjectionProtection:
 *     level: 1
 * </code></pre>
 * <p>This is a defense-in-depth filter, not a complete guarantee. Signature-based detection can be bypassed
 * and always carries a false-positive risk; it does not replace parameterized queries (prepared statements) in
 * the backend, which remain the primary protection against SQL injection.</p>
 * <p>The detection rules are derived from the OWASP Core Rule Set (Apache-2.0). See
 * https://coreruleset.org/ .</p>
 * <p>See <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/security/60-SQL-Injection-Protection.yaml">tutorials/security/60-SQL-Injection-Protection.yaml</a>.</p>
 * @topic 3. Security and Validation
 * @yaml
 * <pre><code>
 * api:
 *   port: 2000
 *   flow:
 *     - limit:
 *         maxBodyLength: 100000
 *     - sqlInjectionProtection:
 *         level: 1
 *         onDetect: block
 *         inspectHeaders: false
 * </code></pre>
 */
@MCElement(name = "sqlInjectionProtection")
public class SqlInjectionProtectionInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(SqlInjectionProtectionInterceptor.class);

    public static final String X_PROTECTION = "X-Protection";

    public enum OnDetect {BLOCK, WARN}

    private int level = 1;
    private boolean inspectHeaders = false;
    private OnDetect onDetect = OnDetect.BLOCK;

    private SqlInjectionProtection protection;

    public SqlInjectionProtectionInterceptor() {
        name = "sql injection protection";
        setAppliedFlow(REQUEST_RESPONSE_FLOW);
    }

    @Override
    public void init() {
        super.init();
        if (level < 1 || level > 4)
            throw new ConfigurationException("sqlInjectionProtection: level must be between 1 and 4, was " + level);
        var ruleSet = SqlInjectionRuleSet.loadCrsRules(level);
        protection = new SqlInjectionProtection(ruleSet, inspectHeaders, router.getConfiguration().getUriFactory());
        log.debug("Loaded {} SQL injection rules (paranoia level <= {})", ruleSet.size(), level);
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        return handle(exc, Flow.REQUEST);
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        return handle(exc, Flow.RESPONSE);
    }

    private Outcome handle(Exchange exc, Flow flow) {
        try {
            final var message = getMessage(exc, flow);
            if (carriesContent(exc, flow, message) && message.getHeader().isContentTypeAmbiguous()) {
                if (onDetect == OnDetect.BLOCK)
                    return rejectAmbiguousContentType(exc, flow);
                // warn never blocks: log it and scan as before, by the first Content-Type line.
                log.info("{} with several Content-Type header fields or one that does not parse, but onDetect=warn, passing through", flow);
            }
            if (carriesContent(exc, flow, message) && SqlInjectionProtection.scansBody(message) && !canDecode(message)) {
                if (onDetect == OnDetect.BLOCK)
                    return rejectUndecodableContentEncoding(exc, flow, message);
                // warn never blocks: log it and scan the encoded body as before.
                log.info("{} with a Content-Encoding that cannot be decoded ({}), but onDetect=warn, passing through",
                        flow, contentCodings(message));
            }

            final var hit = protection.scan(message);
            if (hit.isEmpty())
                return CONTINUE;

            Detection d = hit.get();
            // Detecting a signature is normal gateway operation -> INFO, not WARN.
            if (onDetect == OnDetect.WARN) {
                log.info("SQL injection detected (rule {}) in {} {} but onDetect=warn, passing through: {}",
                        d.rule().id(), flow, d.location(), d.rule().message());
                return CONTINUE;
            }

            log.info("Blocked SQL injection (rule {}) in {} {}: {}",
                    d.rule().id(), flow, d.location(), d.rule().message());
            return block(exc, flow, "it appears to contain a SQL injection attempt");
        } catch (UninspectableBodyException e) {
            if (onDetect == OnDetect.WARN) {
                log.info("{} JSON body exceeds the read limits and was not inspected, but onDetect=warn, passing through: {}",
                        flow, e.getMessage());
                return CONTINUE;
            }
            log.info("Blocked {} JSON body that exceeds the read limits: {}", flow, e.getMessage());
            return block(exc, flow, "its JSON body exceeds the read limits");
        } catch (MessageException e) {
            // Not a scanner error, e.g. the client stopped sending the body: the flow controller describes
            // it, see BodyFailureProblems.bodyFailure()
            throw e;
        } catch (Exception e) {
            log.error("Error inspecting {} for SQL injection", flow, e);
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .status(500)
                    .detail("Error inspecting " + flow + "!")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return ABORT;
        }
    }

    private Outcome block(Exchange exc, Flow flow, String reason) {
        final var request = flow == Flow.REQUEST;
        security(router.getConfiguration().isProduction(), getDisplayName())
                .title((request ? "Request" : "Response") + " blocked by SQL injection protection")
                .status(request ? 400 : 502)
                .detail("%s was rejected because %s.".formatted(request ? "Request" : "Upstream response", reason))
                .buildAndSetResponse(exc);
        exc.getResponse().getHeader().add(X_PROTECTION, "Content violates SQL injection security policy");
        return ABORT;
    }

    /**
     * A response to HEAD may carry the Content-Length of the GET representation, but has no content,
     * see RFC 9110, section 9.3.2.
     */
    private static boolean carriesContent(final Exchange exc, final Flow flow, final Message message) throws ReadingBodyException {
        if (flow == Flow.RESPONSE && exc.getRequest().isHEADRequest())
            return false;
        return !message.isBodyEmpty();
    }

    /**
     * The scanner picks JSON, form or text, and the charset, by the Content-Type. With several
     * Content-Type lines, one whose type and subtype do not parse, or one that declares a charset among
     * parameters that do not parse, the backend may read the body as another type or with another
     * charset than the scanner did, so such a body is not scanned but rejected. With
     * <code>onDetect: warn</code> it is only logged.
     */
    private Outcome rejectAmbiguousContentType(Exchange exc, Flow flow) {
        final var request = flow == Flow.REQUEST;
        log.info("Rejected {} with several Content-Type header fields or one that does not parse", flow);
        user(router.getConfiguration().isProduction(), getDisplayName())
                .title((request ? "Request" : "Response") + " rejected by SQL injection protection")
                .status(request ? 400 : 502)
                .detail("The Content-Type is ambiguous: there are several Content-Type header fields, or it does not parse.")
                .buildAndSetResponse(exc);
        return ABORT;
    }

    /**
     * Membrane decodes a single gzip, deflate or br coding. For any other coding, e.g. <code>zstd</code> or
     * <code>gzip, gzip</code>, the scanner would only get the encoded bytes, so the content cannot be inspected.
     * <code>identity</code> means not encoded (RFC 9110, section 8.4.1).
     */
    private static boolean canDecode(Message message) {
        return message.getHeader().getContentCodings().stream().allMatch("identity"::equalsIgnoreCase)
               || message.isContentEncodingDecoded();
    }

    private static String contentCodings(Message message) {
        return escapeControlCharsForLog(String.join(", ", message.getHeader().getContentCodings()));
    }

    /**
     * A body Membrane cannot decode cannot be scanned. With <code>onDetect: warn</code> it is only logged.
     */
    private Outcome rejectUndecodableContentEncoding(Exchange exc, Flow flow, Message message) {
        final var request = flow == Flow.REQUEST;
        log.info("Rejected {} with a Content-Encoding that cannot be decoded: {}", flow, contentCodings(message));
        user(router.getConfiguration().isProduction(), getDisplayName())
                .title((request ? "Request" : "Response") + " rejected by SQL injection protection")
                .status(request ? 400 : 502)
                .detail("The Content-Encoding cannot be decoded for inspection: only a single gzip, deflate or br coding is supported.")
                .buildAndSetResponse(exc);
        return ABORT;
    }

    /**
     * @description CRS paranoia level (1-4). Higher levels enable more rules: more aggressive detection at the
     * cost of more false positives. Level 1 is recommended for most APIs.
     * @default 1
     */
    @MCAttribute
    public void setLevel(int level) {
        this.level = level;
    }

    public int getLevel() {
        return level;
    }

    /**
     * @description Whether headers are inspected. Applies to the message being scanned: request headers in the
     * request flow, response headers (e.g. from an untrusted upstream behind an outbound gateway) in the response
     * flow. Off by default because legitimate headers (User-Agent, Referer, Set-Cookie, ...) trigger false
     * positives more readily than parameters.
     * @default false
     */
    @MCAttribute
    public void setInspectHeaders(boolean inspectHeaders) {
        this.inspectHeaders = inspectHeaders;
    }

    public boolean isInspectHeaders() {
        return inspectHeaders;
    }

    /**
     * @description What to do on detection: <code>block</code> rejects a detected request with HTTP 400 and a
     * detected response with HTTP 502; <code>warn</code> only logs, allowing the message through (useful while tuning).
     * The same applies to a body with several Content-Type header fields, or with one whose type does not parse
     * or that declares a charset among parameters that do not parse, and to a JSON body that exceeds the JSON
     * read limits (<code>configuration: jsonLimits</code>).
     * For scanned JSON, form and text bodies, this setting also applies to unsupported Content-Encoding values.
     * Membrane supports a single <code>gzip</code> (including its alias <code>x-gzip</code>), <code>deflate</code>
     * or <code>br</code> coding. A header containing only <code>identity</code> values means no encoding.
     * The Content-Encoding check skips binary bodies and images.
     * @default block
     */
    @MCAttribute
    public void setOnDetect(OnDetect onDetect) {
        this.onDetect = onDetect;
    }

    public OnDetect getOnDetect() {
        return onDetect;
    }

    @Override
    public String getShortDescription() {
        return "Protects against SQL injection attacks.";
    }
}
