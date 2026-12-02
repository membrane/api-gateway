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

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;

import java.security.*;
import java.util.*;
import java.util.regex.*;

import static com.predic8.membrane.core.http.MimeType.*;
import static com.predic8.membrane.core.interceptor.discovery.CatalogTestFixtures.*;
import static java.nio.charset.StandardCharsets.*;
import static org.junit.jupiter.api.Assertions.*;

class ApisJsonHtmlRendererTest {

    private static final ObjectMapper om = new ObjectMapper();

    private final ApisJsonHtmlRenderer renderer = new ApisJsonHtmlRenderer(new ApisJsonRenderer("gateway", COLLECTION,
            null, null, null, DAY, DAY, List.of(new CatalogEntry.Contact("API Team", "api@example.com", null))));

    private String render(Catalog catalog) throws Exception {
        return new String(renderer.render(catalog), UTF_8);
    }

    private String render(String apisJson) throws Exception {
        return new String(renderer.render(om.readTree(apisJson)), UTF_8);
    }

    @Test
    void servesHtml() {
        assertEquals(TEXT_HTML_UTF8, renderer.contentType());
    }

    @Test
    void showsTheCollection() throws Exception {
        final var html = render(catalog(describedApi()));

        assertTrue(html.contains("<title>Gateway APIs</title>"));
        assertTrue(html.contains("<h1>Gateway APIs</h1>"));
        assertTrue(html.contains("Every API of this gateway"));
        assertTrue(html.contains("<dt>Maintainers</dt><dd>API Team, <a href=\"mailto:api@example.com\">api@example.com</a></dd>"));
        assertTrue(html.contains("<dt>Modified</dt><dd>2026-01-15</dd>"));
        assertTrue(html.contains("<a class=\"json\" href=\"?format=json\">View as APIs.json</a>"));
    }

    @Test
    void showsAnApiWithItsVersionEndpointTagsAndContact() throws Exception {
        final var html = render(catalog(describedApi()));

        assertTrue(html.contains("<h3>Fruit Shop API <span class=\"version\">2.0.0</span></h3>"));
        assertTrue(html.contains("<p class=\"description\">Showcases REST API design</p>"));
        assertTrue(html.contains("<dt>Endpoint</dt><dd class=\"endpoint\"><a href=\"https://example.com/shop/v2/\">https://example.com/shop/v2/</a></dd>"));
        assertTrue(html.contains("<dt>Tags</dt><dd><ul class=\"tags\"><li>Products</li><li>Orders</li></ul></dd>"));
        assertTrue(html.contains("<dt>Contact</dt><dd>Predic8, "));
    }

    @Test
    void linksTheDocumentationAndTheOpenApiDocumentOnce() throws Exception {
        final var html = render(catalog(describedApi()));

        assertTrue(html.contains("<a href=\"https://example.com/api-docs/ui/fruit-shop-api-v2-0-0\">Documentation</a>"));
        assertTrue(html.contains("<a href=\"https://example.com/api-docs/fruit-shop-api-v2-0-0\">OpenAPI</a>"));
        assertTrue(html.contains("<a href=\"https://example.com/terms\">Terms of service</a>"));
        assertTrue(html.contains("<a href=\"https://www.apache.org/licenses/LICENSE-2.0\">License</a>"));
        assertEquals(1, occurrences(html, ">Documentation</a>"));
    }

    @Test
    void linksTheWsdlOfASoapProxy() throws Exception {
        assertTrue(render(catalog(soapProxy())).contains("<a href=\"http://example.com:2000/cities?wsdl\">WSDL</a>"));
    }

    @Test
    void aDescriptionThatOnlyRepeatsTheNameIsLeftOut() throws Exception {
        assertFalse(render(catalog(plainProxy())).contains("class=\"description\">Shop<"));
    }

    @Test
    void withoutApisThePageSaysSoAndHasNoScript() throws Exception {
        final var html = render(catalog());

        assertTrue(html.contains("No APIs are published here."));
        assertFalse(html.contains("<script>"));
    }

    @Test
    void showsTheMembraneLogoByDefault() throws Exception {
        assertTrue(render(catalog(describedApi())).contains("<div class=\"title\"><svg class=\"logo\" viewBox="));
    }

    @Test
    void showsTheImageOfTheCollectionInsteadOfTheMembraneLogo() throws Exception {
        final var html = render("""
                {"name": "Shop", "image": "https://example.com/logo.svg?size=2&dark=1", "apis": []}
                """);

        assertTrue(html.contains("<div class=\"title\"><img class=\"logo\" src=\"https://example.com/logo.svg?size=2&amp;dark=1\" alt=\"\"><h1>Shop</h1>"));
        assertFalse(html.contains("<svg"));
    }

    @Test
    void anImageThatIsNoHttpUrlKeepsTheMembraneLogo() throws Exception {
        final var html = render("""
                {"name": "Shop", "image": "javascript:alert(1)", "apis": []}
                """);

        assertTrue(html.contains("<svg class=\"logo\""));
        assertFalse(html.contains("alert(1)"));
    }

    @Test
    void everyApiAndTheWholeListCanBeCollapsed() throws Exception {
        final var html = render(catalog(describedApi(), soapProxy()));

        assertTrue(html.contains("<h2 id=\"list-title\">APIs <span class=\"count\">2</span></h2>"));
        assertTrue(html.contains("<div id=\"api-list\">"));
        assertTrue(html.contains("<button type=\"button\" id=\"expand-all\">Expand all</button>"));
        assertTrue(html.contains("<button type=\"button\" id=\"collapse-all\">Collapse all</button>"));
        assertEquals(2, occurrences(html, "<details class=\"box api\" open "));
        assertTrue(html.contains("<summary><h3>Fruit Shop API <span class=\"version\">2.0.0</span></h3></summary>"));
    }

    @Test
    void theFooterLinksToMembrane() throws Exception {
        final var footer = "<footer>Powered by <a href=\"https://www.membrane-api.io\">Membrane API Gateway</a></footer>";

        assertTrue(render(catalog(describedApi())).contains(footer));
        assertTrue(render(catalog()).contains(footer));
    }

    @Test
    void theContentSecurityPolicyAllowsAnImageFromElsewhere() {
        assertTrue(ApisJsonHtmlRenderer.CONTENT_SECURITY_POLICY.contains("img-src http: https:;"));
    }

    @Test
    void theFilterScriptIsTheOneTheContentSecurityPolicyAllows() throws Exception {
        final var html = render(catalog(describedApi()));
        final var script = html.substring(html.indexOf("<script>") + 8, html.indexOf("</script>"));
        final var hash = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(script.getBytes(UTF_8)));

        assertTrue(ApisJsonHtmlRenderer.CONTENT_SECURITY_POLICY.contains("'sha256-%s'".formatted(hash)));
    }

    @Test
    void valuesAreEscapedAndOnlyHttpUrlsBecomeLinks() throws Exception {
        final var html = render("""
                {"name": "<b>Shop</b>", "apis": [{
                  "name": "<script>alert(1)</script>",
                  "baseURL": "javascript:alert(1)",
                  "properties": [{"type": "OpenAPI", "url": "javascript:alert(2)"}]
                }]}
                """);

        assertTrue(html.contains("<h1>&lt;b&gt;Shop&lt;/b&gt;</h1>"));
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
        assertFalse(html.contains("href=\"javascript:"));
        assertFalse(html.contains("alert(2)"));
    }

    /**
     * The specification spells the URL members both ways, so a document from elsewhere may use either.
     */
    @Test
    void readsTheUrlMembersInEitherSpelling() throws Exception {
        final var html = render("""
                {"name": "Shop", "apis": [{
                  "name": "Orders",
                  "humanUrl": "https://example.com/docs",
                  "baseUrl": "https://example.com/orders"
                }]}
                """);

        assertTrue(html.contains("<a href=\"https://example.com/docs\">Documentation</a>"));
        assertTrue(html.contains("<a href=\"https://example.com/orders\">"));
    }

    @Test
    void aPropertyOfAnotherTypeIsLabelledWithItsNameElseItsType() throws Exception {
        final var html = render("""
                {"name": "Shop", "apis": [{
                  "name": "Orders",
                  "properties": [
                    {"type": "x-postman-collection", "name": "Postman", "url": "https://example.com/postman"},
                    {"type": "SignUp", "url": "https://example.com/signup"}
                  ]
                }]}
                """);

        assertTrue(html.contains("<a href=\"https://example.com/postman\">Postman</a>"));
        assertTrue(html.contains("<a href=\"https://example.com/signup\">SignUp</a>"));
    }

    private static int occurrences(String text, String part) {
        return text.split(Pattern.quote(part), -1).length - 1;
    }
}
