/* Copyright 2011, 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.server;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.annot.Required;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.resolver.ResolverMap;
import com.predic8.membrane.core.resolver.ResourceRetrievalException;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.util.URI;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.exceptions.ProblemDetails.internal;
import static com.predic8.membrane.core.exceptions.ProblemDetails.user;
import static com.predic8.membrane.core.http.MimeType.TEXT_HTML;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.resolver.ResolverMap.combine;
import static com.predic8.membrane.core.util.HttpUtil.createHeaders;
import static com.predic8.membrane.core.util.URIUtil.decodePath;
import static com.predic8.membrane.core.util.URIUtil.pathFromFileURI;
import static com.predic8.membrane.core.util.URIUtil.startsWithUriScheme;
import static com.predic8.membrane.core.util.URIValidationUtil.isPchar;
import static com.predic8.membrane.core.util.WebServerUtil.getContentType;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static com.predic8.membrane.core.util.text.TextUtil.linkURL;
import static java.lang.System.currentTimeMillis;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.commons.text.StringEscapeUtils.escapeHtml4;

/**
 * @description Serves static files from a directory, a classpath location, or a URL, based on
 * the request's path. The interceptor chain does not continue past this interceptor: it always
 * finalizes the exchange, either with the contents of a matching file or with an error response,
 * 404 for a path that matches no file and 400 for one that tries to escape the document base.
 * @topic 9. Misc
 * @yaml
 * <pre><code>
 * api:
 *   port: 2000
 *   flow:
 *     - webServer:
 *         docBase: docBase
 *         index: index.html
 * </code></pre>
 */
@MCElement(name = "webServer")
public class WebServerInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(WebServerInterceptor.class.getName());

    private static final String[] EMPTY = new String[0];

    private String docBase = "docBase";
    private boolean docBaseIsNormalized = false;
    private volatile @Nullable Root root;
    private String[] index = EMPTY;
    private boolean generateIndex;

    public WebServerInterceptor() {
        name = "web server";
    }

    public WebServerInterceptor(Router r) {
        name = "web server";
        this.router = r;
    }

    @Override
    public void init() {
        super.init();
        normalizeDocBase();
    }

    private void normalizeDocBase() {
        // deferred init of docBase because router is needed
        docBase = docBase.replaceAll(Pattern.quote("\\"), "/");
        if (docBaseIsNormalized) return;
        if (!docBase.endsWith("/"))
            docBase += "/";
        try {
            this.docBase = getAbsolutePathWithSchemePrefix(docBase);
        } catch (Exception e) {
            log.error("While handling docBase={}", this.docBase, e);
        }
        docBaseIsNormalized = true;
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        try {
            return handleRequestInternal(exc);
        } catch (IOException e) {
            log.error("", e);
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .flow(Flow.REQUEST)
                    .detail("Error serving document")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return ABORT;
        }
    }

    private @NotNull Outcome handleRequestInternal(Exchange exc) throws IOException {
        normalizeDocBase();

        String uri = getUri(exc);
        if (uri == null) return ABORT;

        if (generateIndex) {
            if (router.getResolverMap().getChildren(combine(getBeanBaseLocation(), docBase, uri)) != null) {
                if (tryToReceiveResource(exc, uri))
                    return RETURN;
                if (tryToReceiveResource(exc, uri + "/"))
                    return RETURN;
                Outcome outcome = generateHtmlResponseFromChildren(exc, uri);
                if (outcome != null)
                    return outcome;
            }
        }

        // A directory request: serve the index file directly instead of first trying to read the directory as a file
        if ((uri.isEmpty() || uri.endsWith("/")) && tryToReceiveResource(exc, uri))
            return RETURN;

        try {
            exc.setTimeReqSent(currentTimeMillis());
            exc.setResponse(createResponseInternal(router.getResolverMap(), combine(getBeanBaseLocation(), docBase, uri)));
            exc.setReceived();
            exc.setTimeResReceived(currentTimeMillis());
            return RETURN;
        } catch (Exception e) {
            if (tryToReceiveResource(exc, uri))
                return RETURN;
            if (tryToReceiveResource(exc, uri + "/"))
                return RETURN;
        }

        if (generateIndex) {
            Outcome outcome = generateHtmlResponseFromChildren(exc, uri);
            if (outcome != null) {
                return outcome;
            }
        }

        exc.setResponse(Response.notFound().build());
        return ABORT;
    }

    private @Nullable String getUri(Exchange exc) {
        URI requestUri = getRequestUri(exc);
        if (requestUri == null)
            return null;

        final var rawPath = requestUri.getRawPath();
        if (rawPath == null) {
            rejectPath(exc, exc.getDestinations().getFirst());
            return null;
        }
        final String path;
        try {
            path = decodePath(rawPath);
        } catch (IllegalArgumentException e) {
            rejectPath(exc, rawPath);
            return null;
        }
        log.debug("request: {}", path);

        try {
            if (escapesPath(path) || escapesPath(decodePath(path))) {
                rejectPath(exc, path);
                return null;
            }
        } catch (IllegalArgumentException e) {
            // IllegalArgumentException: the decoded path contains a malformed escape, like "%zz"
            rejectPath(exc, path);
            return null;
        }
        final var uri = toLocation(path.startsWith("/") ? path.substring(1) : path);
        if (resolveInDocBase(uri) == null) {
            rejectPath(exc, path);
            return null;
        }
        return uri;
    }

    /**
     * The decoded request path as a location, which is an encoded URI: every resolver decodes it once when it
     * opens it. So {@code %} is escaped again, and so is every other ASCII character a URI path may not contain,
     * like the space, {@code ?}, {@code #}, {@code [} or {@code |}, and also {@code +}. A non-ASCII character is
     * escaped as its UTF-8 bytes, because a URI may not contain it either. The backslash stays, because it
     * separates directories on Windows.
     */
    private static String toLocation(String path) {
        final var location = new StringBuilder(path.length());
        for (final var b : path.getBytes(UTF_8)) {
            final var c = (char) (b & 0xFF);
            if (isPathCharacter(c))
                location.append(c);
            else
                location.append("%%%02X".formatted((int) c));
        }
        return location.toString();
    }

    private static boolean isPathCharacter(char c) {
        return c != '+' && isPchar(c) || c == '/' || c == '\\';
    }

    /**
     * Answers with 400. The rejected path is not echoed, because it comes from the client.
     */
    private void rejectPath(Exchange exc, String path) {
        log.info("Rejected invalid request path: {}", escapeControlCharsForLog(path));
        user(router.getConfiguration().isProduction(), getDisplayName())
                .title("Invalid path")
                .addSubSee("invalid-path")
                .detail("The request path does not point to a file inside the document base.")
                .buildAndSetResponse(exc);
    }

    /**
     * Resolves {@code uri} against {@link #docBase}, or returns {@code null} if the result lies outside it.
     * A path whose first segment looks like a scheme is not resolved against the document base by
     * {@link ResolverMap#combine}. The root is resolved through the same call as the path, so both come
     * out in the same form.
     */
    private @Nullable String resolveInDocBase(String uri) {
        try {
            final var root = root();
            final var location = combine(getBeanBaseLocation(), docBase, uri);
            return isWithin(root.location(), root.localPath(), location) ? location : null;
        } catch (RuntimeException e) {
            log.debug("Cannot resolve {} against docBase {}", uri, docBase, e);
            return null;
        }
    }

    /**
     * {@link ResolverMap#combine} returns a local file either as a {@code file:} URI or as a plain path, which
     * uses backslashes on Windows. The file resolver decodes both before it opens the file, so a local document
     * base is compared with the decoded, normalized path, and a location that is not local is outside of it.
     * Other document bases are compared as strings.
     */
    static boolean isWithin(String root, String location) {
        return isWithin(root, toAbsoluteLocalPath(root), location);
    }

    private static boolean isWithin(String root, @Nullable Path rootPath, String location) {
        if (rootPath == null)
            return location.equals(root) || location.startsWith(root.endsWith("/") ? root : root + "/");
        final var locationPath = toAbsoluteLocalPath(location);
        return locationPath != null && locationPath.startsWith(rootPath);
    }

    /**
     * The document base as {@link ResolverMap#combine} resolves it, with its local path if it is a local
     * directory. It depends only on the configuration, so it is computed once for each {@link #docBase}
     * instead of on every request.
     */
    private Root root() {
        final var current = root;
        final var currentDocBase = docBase;
        if (current != null && current.docBase().equals(currentDocBase))
            return current;
        final var location = combine(getBeanBaseLocation(), currentDocBase, "");
        final var computed = new Root(currentDocBase, location, toAbsoluteLocalPath(location));
        root = computed;
        return computed;
    }

    private record Root(String docBase, String location, @Nullable Path localPath) {
    }

    /**
     * The local file that the file resolver opens for the location, as a normalized absolute path, or
     * {@code null} if the location is not a local file. A Windows drive letter is not a scheme.
     */
    private static @Nullable Path toAbsoluteLocalPath(String location) {
        if (startsWithUriScheme(location) && !location.startsWith("file:"))
            return null;
        try {
            final var path = Path.of(pathFromFileURI(location));
            return path.isAbsolute() ? path.normalize() : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private @Nullable URI getRequestUri(Exchange exc) {
        try {
            return router.getConfiguration().getUriFactory().create(exc.getDestinations().getFirst());
        } catch (URISyntaxException e) {
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .addSubSee("uri-creation")
                    .detail("Could not create uri")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return null;
        } catch (IllegalArgumentException e) {
            // A malformed escape, like "%zz", rejected by a strict URIFactory
            rejectPath(exc, exc.getDestinations().getFirst());
            return null;
        }
    }

    private boolean tryToReceiveResource(Exchange exc, String uri) {
        for (String i : index) {
            // Appending the index can turn a path that is inside the document base into one that is not,
            // e.g. "classpath:" + "/" + "index.html"
            final var location = resolveInDocBase(uri + i);
            if (location == null) {
                log.debug("Index candidate {} is outside docBase {}", uri + i, docBase);
                continue;
            }
            try {
                Response response = createResponseInternal(router.getResolverMap(), location);
                if (!response.isOk())
                    continue;
                exc.setResponse(response);
                exc.setReceived();
                exc.setTimeResReceived(currentTimeMillis());
                return true;
            } catch (ResourceRetrievalException ignored) {}
        }
        return false;
    }

    private Outcome generateHtmlResponseFromChildren(Exchange exc, String uri) throws FileNotFoundException {
        List<String> children = router.getResolverMap().getChildren(combine(getBeanBaseLocation(), docBase, uri));
        if (children == null) {
            return null;
        }
        Collections.sort(children);
        exc.setResponse(ok().contentType(TEXT_HTML).body(generateHtmlContent(children, determineBaseUri(exc.getOriginalRelativeURI()))).build());
        return RETURN;
    }

    /**
     * The links in the index are relative to the directory the browser requested. Without a trailing slash, the
     * browser resolves them against the parent, so the directory's last segment is repeated. It is taken from the
     * original request path, without query and fragment, because a rewritten or decoded destination can name a
     * different segment. That path is already encoded. The leading {@code ./} keeps a segment like {@code a:b}
     * from being read as a scheme.
     */
    private static String determineBaseUri(String originalRelativeUri) {
        final var end = indexOfQueryOrFragment(originalRelativeUri);
        final var path = originalRelativeUri.substring(0, end);
        final var lastSegment = path.substring(path.lastIndexOf('/') + 1);
        return lastSegment.isEmpty() ? "./" : "./" + lastSegment + "/";
    }

    private static int indexOfQueryOrFragment(String uri) {
        for (var i = 0; i < uri.length(); i++) {
            final var c = uri.charAt(i);
            if (c == '?' || c == '#')
                return i;
        }
        return uri.length();
    }

    private String generateHtmlContent(List<String> children, String baseUri) {
        StringBuilder sb = new StringBuilder();
        sb.append("<html><body><tt>");
        for (String child : children) {
            sb.append("<a href=\"%s\">%s</a><br/>".formatted(escapeHtml4(baseUri + toLocation(child)), escapeHtml4(child)));
        }
        sb.append("</tt></body></html>");
        return sb.toString();
    }

    private boolean escapesPath(String uri) {
        return uri.endsWith("..") || uri.endsWith("../") || uri.endsWith("..\\") //
                || uri.contains("/../") || uri.contains("..\\") || uri.contains(":/") || uri.contains("file:\\") //
                || uri.startsWith("..");
    }

    public Response createResponse(ResolverMap rr, String resPath) {
        try {
            return createResponseInternal(rr, resPath);
        } catch (Exception e) {
            return internal(router.getConfiguration().isProduction(), getDisplayName())
                    .title("Could not resolve file")
                    .internal("path", resPath)
                    .exception(e)
                    .build();
        }
    }

    private Response createResponseInternal(ResolverMap rr, String resPath) throws ResourceRetrievalException {
        return ok()
                .header(createHeaders(getContentType(resPath)))
                .body(rr.resolve(resPath), true)
                .build();
    }

    public String getDocBase() {
        return docBase;
    }

    /**
     * @description Sets path to the directory that contains the web content.
     * @default docBase
     * @example docBase
     */
    @Required
    @MCAttribute
    public void setDocBase(String docBase) {
        this.docBase = docBase;
        docBaseIsNormalized = false;
    }

    private String getAbsolutePathWithSchemePrefix(String path) {
        try {
            Path p = Paths.get(path);
            if (p.isAbsolute())
                return p.toUri().toString();
        } catch (Exception ignored) {
        }
        return getNewPath(path);
    }

    private @NotNull String getNewPath(String path) {
        String newPath = combine(getBeanBaseLocation(), path);
        if (newPath.endsWith(File.separator + File.separator))
            newPath = newPath.substring(0, newPath.length() - 1);
        if (!newPath.endsWith("/"))
            return newPath + "/";
        return newPath;
    }

    public String getIndex() {
        return StringUtils.join(index, ",");
    }

    /**
     * @description Comma-separated list of file names tried, in order, when a request resolves
     * to a directory rather than a file.
     */
    @MCAttribute
    public void setIndex(String i) {
        if (i == null)
            index = EMPTY;
        else
            index = i.split(",");
    }

    @SuppressWarnings("unused")
    public boolean isGenerateIndex() {
        return generateIndex;
    }

    /**
     * @description Whether to generate an HTML directory listing when a requested directory has
     * no matching index file.
     */
    @MCAttribute
    public void setGenerateIndex(boolean generateIndex) {
        this.generateIndex = generateIndex;
    }

    @Override
    public String getShortDescription() {
        return "Serves static files from<br/>" + linkURL(docBase) + " .";
    }

}
