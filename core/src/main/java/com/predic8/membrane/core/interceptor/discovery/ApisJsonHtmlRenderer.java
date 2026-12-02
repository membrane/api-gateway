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

import com.fasterxml.jackson.databind.JsonNode;

import java.security.*;
import java.util.*;
import java.util.stream.*;

import static com.predic8.membrane.core.http.MimeType.*;
import static java.nio.charset.StandardCharsets.*;
import static java.util.stream.Collectors.*;
import static org.apache.commons.text.StringEscapeUtils.*;

/**
 * Renders an APIs.json document as an HTML overview for a human in a browser. It reads nothing but
 * the APIs.json document {@link ApisJsonRenderer} produces, so the page shows exactly what a
 * crawler gets, and {@link #render(JsonNode)} works for any APIs.json document.
 * <p>
 * Names, descriptions and links come from OpenAPI documents the gateway operator did not
 * necessarily write, so every value is escaped, and only <code>http</code> and <code>https</code>
 * URLs become links or the logo. The page's own filter script is the only one {@link #CONTENT_SECURITY_POLICY}
 * lets run.
 */
public class ApisJsonHtmlRenderer implements CatalogRenderer {

    static final String FORMAT_PARAMETER = "format";
    static final String JSON_FORMAT = "json";

    // Labels for the property types of the APIs.json specification; any other type is shown as it is.
    private static final Map<String, String> PROPERTY_LABELS = Map.of(
            "OpenAPI", "OpenAPI",
            "Swagger", "OpenAPI",
            "WSDL", "WSDL",
            "Documentation", "Documentation",
            "TermsOfService", "Terms of service",
            "InterfaceLicense", "License");

    // The "M" of distribution/media/membrane-logo.svg, inline so the page needs no request of its own for it.
    private static final String MEMBRANE_LOGO = """
            <svg class="logo" viewBox="20 8 228 231" role="img" aria-label="Membrane"><path fill="#2eccf1" d="m 131.28516,236.75186 -9.03521,0.0696 v -33.31892 -33.31893 l 0.30503,-0.10167 0.30503,-0.10168 16.32208,-79.890683 16.32208,-79.890683 33.77602,-0.06715 33.77601,-0.06715 v 86.779871 86.779868 l 6.72593,0.0706 6.72593,0.0706 -16.79379,25.79687 -16.79379,25.79688 -0.46894,0.73715 -0.46893,0.73715 -17.20136,-26.53403 -17.20136,-26.53402 6.83607,-0.0705 6.83607,-0.0705 V 119.73202 55.839539 l -0.33073,0.0011 -0.33073,0.0011 -20.13509,90.420219 -20.1351,90.42022 z"/><path fill="#2f93f1" d="M 42.874951,236.81454 H 21.972868 V 123.43958 10.064618 l 33.932812,0.06715 33.932812,0.06715 16.186138,79.904166 16.18613,79.90417 0.0196,33.40721 0.0196,33.40721 -8.7725,-0.0697 -8.77251,-0.0697 -20.133222,-90.41973 -20.133226,-90.419741 -0.330729,-0.0016 -0.330729,-0.0016 v 90.487501 90.4875 z"/></svg>""";

    private static final String STYLE = """
            :root { color-scheme: light dark; --bg: #eeeeee; --box: #ffffff; --text: #1f2328; --muted: #59636e;
                    --line: #dddddd; --link: #087bc1; --stripe: #f6f6f6; }
            @media (prefers-color-scheme: dark) {
                :root { --bg: #16181c; --box: #22252a; --text: #e6e6e6; --muted: #9aa1a9;
                        --line: #363a40; --link: #7ab7ff; --stripe: #272a30; }
            }
            * { box-sizing: border-box; }
            body { margin: 0; padding: 1em; background: var(--bg); color: var(--text); line-height: 1.4;
                   font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Arial, sans-serif; }
            .box { max-width: 70rem; margin: 0 auto 1em; padding: 1em 1.5em; background: var(--box);
                   border-radius: 10px; box-shadow: 0 0 20px rgba(0, 0, 0, 0.15); }
            h1, h2, h3 { margin: 0 0 0.4em; overflow-wrap: anywhere; }
            h2, h3 { font-size: 1.25em; }
            .title { display: flex; flex-wrap: wrap; align-items: center; gap: 0.8em; margin: 0 0 0.4em; }
            .title h1 { margin: 0; }
            .logo { flex: none; height: 3em; width: auto; max-width: 12em; object-fit: contain; }
            .json { margin-left: auto; font-size: 0.9em; }
            a { color: var(--link); }
            summary { cursor: pointer; }
            summary h3 { display: inline; margin: 0; }
            summary:hover h3, .toggle:hover { color: var(--link); }
            details[open] > summary { margin-bottom: 0.6em; }
            dl { display: grid; grid-template-columns: max-content 1fr; gap: 0.3em 1em; margin: 0.8em 0 0; align-items: baseline; }
            details dl { margin: 0; }
            dt { color: var(--muted); }
            dd { margin: 0; overflow-wrap: anywhere; }
            .description { white-space: pre-wrap; margin: 0 0 0.8em; }
            .description:last-child, .description + dl { margin-bottom: 0; margin-top: 0; }
            .version { font-size: 0.7em; font-weight: normal; padding: 0.15em 0.6em; border-radius: 1em;
                       border: 1px solid var(--line); vertical-align: middle; }
            .empty, .matches, .count { color: var(--muted); }
            .endpoint { font-family: monospace; }
            .endpoint a { text-decoration: none; }
            .endpoint a:hover { text-decoration: underline; }
            .links a { margin-right: 1em; }
            .tags { list-style: none; padding: 0; margin: 0; display: flex; flex-wrap: wrap; gap: 0.4em; }
            .tags li { background: var(--stripe); border: 1px solid var(--line); border-radius: 1em; padding: 0.1em 0.7em; font-size: 0.85em; }
            .toolbar { position: sticky; top: 0; z-index: 1; display: flex; flex-wrap: wrap; align-items: center; gap: 0.6em 1em; padding: 0.7em 1.5em; }
            .toolbar h2 { margin: 0; }
            .count { font-weight: normal; }
            .controls { flex: 1 1 24em; display: flex; flex-wrap: wrap; align-items: center; gap: 0.6em; }
            .controls input { flex: 1 1 14em; min-width: 0; }
            .controls input, .controls button { font: inherit; color: inherit; padding: 0.4em 0.7em;
                             background: var(--bg); border: 1px solid var(--line); border-radius: 6px; }
            .controls button { cursor: pointer; }
            .controls button:hover { border-color: var(--link); }
            .toggle { font: inherit; color: inherit; background: none; border: 0; padding: 0; cursor: pointer; }
            .toggle::before { content: "\\25BE\\00A0"; }
            .toggle[aria-expanded="false"]::before { content: "\\25B8\\00A0"; }
            .toolbar :focus-visible { outline: 2px solid var(--link); outline-offset: 1px; }
            .matches { font-size: 0.9em; white-space: nowrap; }
            footer { max-width: 70rem; margin: 2em auto 0; padding: 1.5em; text-align: center; font-size: 0.9em;
                     color: var(--muted); border-top: 1px solid var(--line); }
            @media (max-width: 40em) {
                body { padding: 0.5em; }
                .box, .toolbar { padding: 0.8em 1em; }
                .toolbar { position: static; }
            }
            [hidden] { display: none !important; }
            """;

    /**
     * An API is shown when every search term occurs in its name, description, URL or tags. The
     * script turns the list heading into the button that shows and hides the whole list, as
     * without the script there is nothing to toggle it.
     */
    private static final String SCRIPT = """
            (() => {
              const list = document.getElementById("api-list");
              const filter = document.getElementById("filter");
              const matches = document.getElementById("matches");
              const noMatch = document.getElementById("no-match");
              const apis = Array.from(document.querySelectorAll("details.api"));
              const title = document.getElementById("list-title");
              const toggle = document.createElement("button");
              toggle.type = "button";
              toggle.className = "toggle";
              toggle.setAttribute("aria-controls", "api-list");
              toggle.append(...title.childNodes);
              title.append(toggle);
              function showList(shown) {
                list.hidden = !shown;
                toggle.setAttribute("aria-expanded", String(shown));
              }
              function apply() {
                const terms = filter.value.toLowerCase().split(/\\s+/).filter(Boolean);
                let count = 0;
                for (const api of apis) {
                  api.hidden = !terms.every(term => api.dataset.search.includes(term));
                  if (!api.hidden) count++;
                }
                matches.textContent = terms.length === 0 ? "" : count + " of " + apis.length + " APIs";
                noMatch.hidden = count > 0;
                if (terms.length > 0) showList(true);
              }
              function openAll(open) {
                apis.forEach(api => api.open = open);
                showList(true);
              }
              toggle.addEventListener("click", () => showList(list.hidden));
              filter.addEventListener("input", apply);
              filter.addEventListener("keydown", event => {
                if (event.key === "Escape") {
                  filter.value = "";
                  apply();
                }
              });
              document.getElementById("expand-all").addEventListener("click", () => openAll(true));
              document.getElementById("collapse-all").addEventListener("click", () => openAll(false));
              showList(true);
              document.getElementById("controls").hidden = false;
            })();
            """;

    /**
     * Allows the page's own script by its hash and nothing else, so markup that slipped past the
     * escaping still cannot run a script. Images may come from anywhere, as the logo can.
     */
    static final String CONTENT_SECURITY_POLICY =
            "default-src 'none'; style-src 'unsafe-inline'; img-src http: https:; script-src 'sha256-%s'".formatted(sha256(SCRIPT));

    private final ApisJsonRenderer apisJson;

    public ApisJsonHtmlRenderer(ApisJsonRenderer apisJson) {
        this.apisJson = apisJson;
    }

    private static String sha256(String text) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java platform supports SHA-256.", e);
        }
    }

    @Override
    public String contentType() {
        return TEXT_HTML_UTF8;
    }

    @Override
    public byte[] render(Catalog catalog) {
        return render(apisJson.toJson(catalog));
    }

    byte[] render(JsonNode document) {
        final var name = text(document, "name");
        final var html = new StringBuilder("""
                <!DOCTYPE html>
                <html lang="en">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>%s</title>
                <style>
                %s</style>
                </head>
                <body>
                """.formatted(escape(name), STYLE));
        renderHeader(html, document);
        final var apis = document.path("apis");
        if (apis.isEmpty())
            html.append("<p class=\"box empty\">No APIs are published here.</p>\n");
        else
            renderApis(html, apis);
        html.append("<footer>Powered by <a href=\"https://www.membrane-api.io\">Membrane API Gateway</a></footer>\n");
        html.append("</body>\n</html>\n");
        return html.toString().getBytes(UTF_8);
    }

    private static void renderHeader(StringBuilder html, JsonNode document) {
        // A browser always prefers HTML, so the JSON is only reachable through the query parameter.
        html.append("<header class=\"box\">\n<div class=\"title\">%s<h1>%s</h1><a class=\"json\" href=\"?%s=%s\">View as APIs.json</a></div>\n"
                .formatted(logo(document), escape(text(document, "name")), FORMAT_PARAMETER, JSON_FORMAT));
        if (text(document, "description") != null)
            html.append("<p class=\"description\">%s</p>\n".formatted(escape(text(document, "description"))));
        final var details = new StringBuilder();
        final var maintainers = contacts(document.path("maintainers"));
        if (!maintainers.isEmpty())
            definition(details, "Maintainers", maintainers);
        if (text(document, "modified") != null)
            definition(details, "Modified", escape(text(document, "modified")));
        if (!details.isEmpty())
            html.append("<dl>\n").append(details).append("</dl>\n");
        html.append("</header>\n");
    }

    private static String logo(JsonNode document) {
        final var image = text(document, "image");
        if (!isHttpUrl(image))
            return MEMBRANE_LOGO;
        return "<img class=\"logo\" src=\"%s\" alt=\"\">".formatted(escape(image));
    }

    private static void renderApis(StringBuilder html, JsonNode apis) {
        renderToolbar(html, apis.size());
        html.append("<div id=\"api-list\">\n<p class=\"box empty\" id=\"no-match\" hidden>No API matches the filter.</p>\n");
        apis.forEach(api -> renderApi(html, api));
        html.append("</div>\n");
        html.append("<script>").append(SCRIPT).append("</script>\n");
    }

    private static void renderToolbar(StringBuilder html, int count) {
        html.append("""
                <div class="box toolbar">
                <h2 id="list-title">APIs <span class="count">%d</span></h2>
                <div class="controls" id="controls" hidden>
                <input type="search" id="filter" placeholder="Filter by name, description, URL or tag" aria-label="Filter APIs" autocomplete="off">
                <span class="matches" id="matches" aria-live="polite"></span>
                <button type="button" id="expand-all">Expand all</button>
                <button type="button" id="collapse-all">Collapse all</button>
                </div>
                </div>
                """.formatted(count));
    }

    private static void renderApi(StringBuilder html, JsonNode api) {
        final var name = text(api, "name");
        html.append("<details class=\"box api\" open data-search=\"%s\">\n<summary><h3>%s".formatted(escape(searchText(api)), escape(name)));
        if (text(api, "version") != null)
            html.append(" <span class=\"version\">%s</span>".formatted(escape(text(api, "version"))));
        html.append("</h3></summary>\n");
        // A proxy without a description of its own repeats its name there, which says nothing new.
        final var description = text(api, "description");
        if (description != null && !description.equals(name))
            html.append("<p class=\"description\">%s</p>\n".formatted(escape(description)));
        final var details = new StringBuilder();
        final var baseUrl = url(api, "baseURL", "baseUrl");
        if (baseUrl != null)
            details.append("<dt>Endpoint</dt><dd class=\"endpoint\">%s</dd>\n".formatted(link(baseUrl, baseUrl)));
        final var links = links(api);
        if (!links.isEmpty())
            details.append("<dt>Links</dt><dd class=\"links\">%s</dd>\n".formatted(links));
        if (!api.path("tags").isEmpty())
            definition(details, "Tags", tags(api.path("tags")));
        final var contact = contacts(api.path("contact"));
        if (!contact.isEmpty())
            definition(details, "Contact", contact);
        if (!details.isEmpty())
            html.append("<dl>\n").append(details).append("</dl>\n");
        html.append("</details>\n");
    }

    private static String searchText(JsonNode api) {
        return Stream.concat(
                        Stream.of(text(api, "name"), text(api, "version"), text(api, "description"), url(api, "baseURL", "baseUrl")),
                        stream(api.path("tags")).map(JsonNode::asText))
                .filter(Objects::nonNull).collect(joining(" ")).toLowerCase(Locale.ROOT);
    }

    /**
     * The human URL leads, as it is the page a reader most likely wants. A
     * <code>Documentation</code> property pointing at the same page is not repeated.
     */
    private static String links(JsonNode api) {
        final var links = new ArrayList<String>();
        final var humanUrl = url(api, "humanURL", "humanUrl");
        if (isHttpUrl(humanUrl))
            links.add(link(humanUrl, "Documentation"));
        for (final var property : api.path("properties")) {
            final var url = text(property, "url");
            if (!isHttpUrl(url) || url.equals(humanUrl))
                continue;
            links.add(link(url, propertyLabel(property)));
        }
        return String.join("\n", links);
    }

    private static String propertyLabel(JsonNode property) {
        final var type = text(property, "type");
        final var label = PROPERTY_LABELS.get(type);
        if (label != null)
            return label;
        final var name = text(property, "name");
        if (name != null)
            return name;
        return type != null ? type : "Link";
    }

    private static String tags(JsonNode tags) {
        return stream(tags).map(tag -> "<li>%s</li>".formatted(escape(tag.asText()))).collect(joining("", "<ul class=\"tags\">", "</ul>"));
    }

    /**
     * APIs.json contacts are vCards in JSON, of which the name, email and URL are shown.
     */
    private static String contacts(JsonNode contacts) {
        return stream(contacts).map(ApisJsonHtmlRenderer::contact).filter(contact -> !contact.isEmpty()).collect(joining("; "));
    }

    private static String contact(JsonNode contact) {
        final var parts = new ArrayList<String>();
        if (text(contact, "FN") != null)
            parts.add(escape(text(contact, "FN")));
        final var email = text(contact, "email");
        if (email != null)
            parts.add("<a href=\"mailto:%s\">%s</a>".formatted(escape(email), escape(email)));
        if (text(contact, "url") != null)
            parts.add(link(text(contact, "url"), text(contact, "url")));
        return String.join(", ", parts);
    }

    private static void definition(StringBuilder html, String term, String renderedValue) {
        html.append("<dt>%s</dt><dd>%s</dd>\n".formatted(term, renderedValue));
    }

    /**
     * The specification spells these members <code>humanUrl</code> and <code>baseUrl</code> in its
     * field list and <code>humanURL</code> and <code>baseURL</code> in its examples, so both are read.
     */
    private static String url(JsonNode node, String name, String alternativeName) {
        final var url = text(node, name);
        return url != null ? url : text(node, alternativeName);
    }

    private static String text(JsonNode node, String name) {
        final var value = node.path(name);
        return value.isValueNode() && !value.isNull() ? value.asText() : null;
    }

    private static Stream<JsonNode> stream(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }

    /**
     * A link when the URL is <code>http</code> or <code>https</code>, the escaped text otherwise.
     */
    private static String link(String url, String text) {
        if (!isHttpUrl(url))
            return escape(text);
        return "<a href=\"%s\">%s</a>".formatted(escape(url), escape(text));
    }

    private static boolean isHttpUrl(String url) {
        if (url == null)
            return false;
        final var lower = url.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static String escape(String text) {
        return text == null ? "" : escapeHtml4(text);
    }
}
