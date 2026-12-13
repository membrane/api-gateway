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
package com.predic8.membrane.core.interceptor.discovery;

import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.util.*;
import org.slf4j.*;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.*;
import java.util.*;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.interceptor.discovery.ApisJsonHtmlRenderer.*;
import static com.predic8.membrane.core.util.DateAndTimeUtil.*;
import static com.predic8.membrane.core.util.URLParamUtil.*;
import static java.nio.charset.StandardCharsets.*;

/**
 * @description Publishes every API deployed on this gateway as an APIs.json 0.24 document, a
 * collection a crawler or registry can index. The catalog is collected from the running
 * configuration on each request and therefore never goes stale.
 * <p>
 * APIs.json treats the <code>aid</code> of the collection and of each API as a stable identity.
 * Without <code>baseUrl</code> those identifiers are built from the host each client used, so two
 * crawlers that reach the gateway under different names index two different collections. Set
 * <code>baseUrl</code> when the document is meant for crawlers or registries.
 * </p>
 * <p>
 * An API described by an OpenAPI document is listed with the title, description and version from
 * that document, plus links to the document itself and to its Swagger UI. A SOAP proxy is listed
 * with a link to the WSDL the gateway publishes. Any other proxy is listed with its own name and
 * URL. Internal proxies and proxies whose initialisation failed are left out. The tags of the
 * listed APIs become the tags of the collection.
 * </p>
 * <p>
 * A client that prefers <code>text/html</code>, such as a browser, gets an HTML overview of the
 * same document, with links to the documentation, the OpenAPI documents and the WSDLs of the APIs.
 * Every other client gets the JSON, and so does <code>?format=json</code>, which the page links to. The page shows the
 * Membrane logo unless <code>image</code> names another one.
 * </p>
 * <p>
 * Answers every request that reaches it and ends the flow, so give it an api of its own. RFC 9727
 * reserves <code>/.well-known/api-catalog</code> for its own format, so that path is refused here.
 * </p>
 * <pre>
 * apisJson:
 *   [ baseUrl: &lt;url&gt; ]
 *   [ tags:
 *       - include | exclude: &lt;tag&gt; ]
 *   [ collectionId: &lt;id&gt; ]
 *   [ name: &lt;name&gt; ]
 *   [ description: &lt;text&gt; ]
 *   [ type: index | collection | blueprint ]
 *   [ kind: &lt;kind&gt; ]
 *   [ image: &lt;url&gt; ]
 *   [ created: &lt;yyyy-mm-dd&gt; ]
 *   [ modified: &lt;yyyy-mm-dd&gt; ]
 *   [ maintainers:
 *       - [ name: &lt;name&gt; ]
 *         [ email: &lt;email&gt; ]
 *         [ url: &lt;url&gt; ] ]
 * </pre>
 * @topic 5. OpenAPI
 * @yaml <pre><code>
 * api:
 *   port: 2000
 *   path:
 *     uri: /apis.json
 *   flow:
 *     - apisJson:
 *         baseUrl: https://api.example.com
 *         collectionId: gateway
 *         name: Example APIs
 *         maintainers:
 *           - name: API Team
 *             url: https://example.com/api-team
 * </code></pre>
 */
@MCElement(name = "apisJson")
public class ApisJsonInterceptor extends AbstractCollectionDiscoveryInterceptor {

    private static final Logger log = LoggerFactory.getLogger(ApisJsonInterceptor.class);

    private static final MediaType HTML = new MediaType("text", "html", UTF_8);
    private static final MediaType JSON = new MediaType("application", "json", UTF_8);

    public enum CollectionType {
        INDEX("Index"), COLLECTION("Collection"), BLUEPRINT("Blueprint");

        private final String value;

        CollectionType(String value) {
            this.value = value;
        }
    }

    private String collectionId = "apis";
    private CollectionType type;
    private String kind;
    private String image;
    private LocalDate created = LocalDate.now();
    private LocalDate modified = LocalDate.now();
    private List<ProxyContact> maintainers = List.of();

    private CatalogRenderer htmlRenderer;

    @Override
    public void init() {
        super.init();
        htmlRenderer = new ApisJsonHtmlRenderer(createRenderer());
    }

    @Override
    protected ApisJsonRenderer createRenderer() {
        return new ApisJsonRenderer(collectionId, collection(), type == null ? null : type.value, kind, image, created, modified, maintainers.stream()
                .map(maintainer -> new CatalogEntry.Contact(maintainer.getName(), maintainer.getEmail(), maintainer.getUrl()))
                .toList());
    }

    @Override
    protected CatalogRenderer negotiate(Exchange exc, CatalogRenderer renderer) {
        if (asksForJson(exc))
            return renderer;
        return acceptsHtml(exc) ? htmlRenderer : renderer;
    }

    // A browser always prefers HTML, so without this the HTML page could not link to the JSON.
    private boolean asksForJson(Exchange exc) {
        try {
            final var format = getParams(router.getConfiguration().getUriFactory(), exc).get(FORMAT_PARAMETER);
            return format != null && format.contains(JSON_FORMAT);
        } catch (URISyntaxException | IOException e) {
            log.debug("Ignoring the query of the malformed request URI '{}'.", exc.getRequest().getUri());
            return false;
        }
    }

    /**
     * Whether the client accepts HTML with a higher quality than JSON (RFC 9110 §12.5.1). On a
     * tie JSON wins, so a crawler that accepts anything still gets it, and so does a malformed header.
     */
    private static boolean acceptsHtml(Exchange exc) {
        final var accept = exc.getRequest().getHeader().getNormalizedValue(ACCEPT);
        if (accept == null)
            return false;
        try {
            final var ranges = MediaType.parseMediaTypes(accept);
            // Spring checks the range of a lowercase q only, so an uppercase Q can be NaN, infinite or above 1.
            if (!ranges.stream().allMatch(range -> range.getQualityValue() >= 0.0 && range.getQualityValue() <= 1.0))
                return false;
            final var html = quality(ranges, HTML);
            return html > 0.0 && html > quality(ranges, JSON);
        } catch (IllegalArgumentException e) {
            // Also NumberFormatException: Spring validates only a lowercase q, a malformed Q fails on reading.
            log.debug("Ignoring malformed Accept header '{}'.", accept);
            return false;
        }
    }

    // The most specific media range that matches decides, e.g. application/json;q=0.1 overrides */*.
    private static double quality(List<MediaType> ranges, MediaType offered) {
        return ranges.stream()
                .filter(range -> range.includes(offered) && parametersMatch(range, offered))
                .max(Comparator.comparingInt(ApisJsonInterceptor::specificity))
                .map(MediaType::getQualityValue)
                .orElse(0.0);
    }

    // Spring's includes() ignores parameters, so text/html;charset=iso-8859-1 would match UTF-8 HTML.
    private static boolean parametersMatch(MediaType range, MediaType offered) {
        return range.getParameters().entrySet().stream()
                .filter(parameter -> !parameter.getKey().equalsIgnoreCase("q"))
                .allMatch(parameter -> unquote(parameter.getValue()).equalsIgnoreCase(offered.getParameter(parameter.getKey())));
    }

    private static String unquote(String value) {
        return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"") ? value.substring(1, value.length() - 1) : value;
    }

    // RFC 9110 §12.5.1: a range with parameters is more specific than the same range without.
    private static int specificity(MediaType range) {
        if (range.isWildcardType())
            return 0;
        if (range.isWildcardSubtype())
            return 1;
        return range.getParameters().keySet().stream().anyMatch(name -> !name.equalsIgnoreCase("q")) ? 3 : 2;
    }

    @Override
    protected void addHeaders(Response.ResponseBuilder response, Catalog catalog, CatalogRenderer negotiated) {
        // The answer is HTML or JSON depending on Accept, so caches must key on it.
        response.header(VARY, ACCEPT);
        if (negotiated == htmlRenderer)
            response.header(Header.CONTENT_SECURITY_POLICY, ApisJsonHtmlRenderer.CONTENT_SECURITY_POLICY);
    }

    public String getCollectionId() {
        return collectionId;
    }

    /**
     * @description Identifier of the collection itself, forming the second half of its
     * <code>&lt;domain&gt;:&lt;collectionId&gt;</code> identifier.
     * @default apis
     * @example gateway
     */
    @MCAttribute
    public void setCollectionId(String collectionId) {
        this.collectionId = collectionId;
    }

    public CollectionType getType() {
        return type;
    }

    /**
     * @description Type of the collection: <code>index</code> for the description of a single API,
     * <code>collection</code> for several APIs, <code>blueprint</code> for the design of a new API.
     * Without it, the document has no type.
     * @example collection
     */
    @MCAttribute
    public void setType(CollectionType type) {
        this.type = type;
    }

    public String getKind() {
        return kind;
    }

    /**
     * @description Kind of entity the collection describes, such as <code>company</code>,
     * <code>government</code>, <code>opensource</code>, <code>standard</code>, <code>contract</code>
     * or <code>topic</code>. Without it, the document has no kind.
     * @example company
     */
    @MCAttribute
    public void setKind(String kind) {
        this.kind = kind;
    }

    public String getImage() {
        return image;
    }

    /**
     * @description Absolute URL of the collection's logo. It becomes the <code>image</code> of the
     * APIs.json document and replaces the Membrane logo on the HTML overview.
     * @example https://example.com/logo.svg
     */
    @MCAttribute
    public void setImage(String image) {
        this.image = validImage(image);
    }

    private String validImage(String image) {
        try {
            final var uri = new URI(image);
            final var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if ((scheme.equals("http") || scheme.equals("https")) && uri.getHost() != null)
                return image;
        } catch (URISyntaxException ignored) {
            // Reported below together with every other malformed value.
        }
        throw new ConfigurationException("Cannot use %s/@image \"%s\". Expected an absolute http or https URL, such as https://example.com/logo.svg."
                .formatted(elementName(), image));
    }

    public LocalDate getCreated() {
        return created;
    }

    /**
     * @description Day the collection was created, as an ISO date. APIs.json requires the member,
     * so the document always carries it.
     * @default the day the configuration was loaded
     * @example 2026-01-15
     */
    @MCAttribute
    public void setCreated(String created) {
        this.created = parseIsoDate(elementName(), "created", created);
    }

    public LocalDate getModified() {
        return modified;
    }

    /**
     * @description Day the collection last changed, as an ISO date. APIs.json requires the member,
     * so the document always carries it.
     * @default the day the configuration was loaded
     * @example 2026-01-15
     */
    @MCAttribute
    public void setModified(String modified) {
        this.modified = parseIsoDate(elementName(), "modified", modified);
    }

    public List<ProxyContact> getMaintainers() {
        return maintainers;
    }

    /**
     * @description People or teams maintaining the collection, each with a name, an email address
     * or a web page.
     */
    @MCChildElement(order = 1)
    public void setMaintainers(List<ProxyContact> maintainers) {
        this.maintainers = List.copyOf(maintainers);
    }

    @Override
    public String getDisplayName() {
        return "APIs.json";
    }

    @Override
    public String getShortDescription() {
        return "Publishes all deployed APIs as an APIs.json document.";
    }
}
