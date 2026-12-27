/* Copyright 2012-2013 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.resolver;

import com.google.common.base.Objects;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.kubernetes.KubernetesSchemaResolver;
import com.predic8.membrane.core.kubernetes.client.KubernetesClientFactory;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.transport.http.HttpClient;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.util.*;
import com.predic8.membrane.core.util.functionalInterfaces.ExceptionThrowingConsumer;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.ls.LSResourceResolver;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.security.InvalidParameterException;
import java.util.List;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.util.URIFactory.DEFAULT_URI_FACTORY;
import static com.predic8.membrane.core.util.URIUtil.*;

/**
 * A ResolverMap consists of a list of {@link SchemaResolver}s.
 * <p>
 * It is itself a {@link Resolver}: Requests to resolve a URL are delegated
 * to the corresponding {@link SchemaResolver} child depending on the URL's
 * schema.
 * <p>
 * Note that this class is not thread-safe! The ResolverMap is setup during
 * Membrane's single-threaded startup and is only used read-only thereafter.
 */
@MCElement(name = "resolverMap")
public class ResolverMap implements Cloneable, Resolver {

    private static final Logger log = LoggerFactory.getLogger(ResolverMap.class.getName());

    private int count = 0;
    private String[] schemas;
    private SchemaResolver[] resolvers;


    /**
     * Creates an HTTP client for each resolved HTTP URL and closes it right away, so the map holds no client and no
     * connection closer timer thread (#3483).
     */
    public ResolverMap() {
        this(HTTPSchemaResolver.withClientPerCall(() -> new HttpClient(new HttpClientConfiguration())), null);
    }

    public ResolverMap(HttpClient httpClient, KubernetesClientFactory kubernetesClientFactory) {
        this(new HTTPSchemaResolver(httpClient), kubernetesClientFactory);
    }

    private ResolverMap(HTTPSchemaResolver httpSchemaResolver, KubernetesClientFactory kubernetesClientFactory) {
        schemas = new String[10];
        resolvers = new SchemaResolver[10];

        // the default config
        addSchemaResolver(new ClasspathSchemaResolver());
        addSchemaResolver(httpSchemaResolver);
        addSchemaResolver(new KubernetesSchemaResolver(kubernetesClientFactory));
        addSchemaResolver(new FileSchemaResolver());
    }

    private ResolverMap(ResolverMap other) {
        count = other.count;
        schemas = new String[other.schemas.length];
        resolvers = new SchemaResolver[other.resolvers.length];

        System.arraycopy(other.schemas, 0, schemas, 0, count);
        System.arraycopy(other.resolvers, 0, resolvers, 0, count);
    }

    /**
     * First param is the parent. The following params will be combined to one path
     * e.g. "/foo/bar", "baz/x.yaml" ", "soo" => "/foo/bar/baz/soo"
     * See ResolverMapCombinedTest
     *
     * @param locations List of relative paths
     * @return combined path
     */
    public static String combine(URIFactory factory, String... locations) {
        var resolved = combineInternal(factory,locations);
        log.debug("Resolved locations: {} to: {}", locations, resolved);
        return resolved;
    }

    public static String combine(String... locations) {
        return combine(DEFAULT_URI_FACTORY,locations);
    }

    /**
     * Like {@link #combine(String...)}, but for a location that names a file and is no URI reference, e.g. a keystore.
     * Below an absolute path, characters like {@code #}, {@code ?} and {@code [} are part of the file name.
     * {@link #combine(String...)} would cut {@code client#production.p12} to {@code client}, which may be another file.
     * <p>
     * Escapes are kept, because {@link FileSchemaResolver} decodes them when it opens the file.
     *
     * @param baseLocation file or, if it ends with a slash, directory the location is relative to, can be null
     * @param location     path of the file or a location with its own scheme
     * @return combined path
     */
    public static String combineFile(@Nullable String baseLocation, String location) {
        if (baseLocation == null || hasScheme(baseLocation) || hasScheme(location) || isKubernetesLocation(location))
            return combine(baseLocation, location);
        final var file = Path.of(location.replace('\\', '/'));
        // combine() would append an absolute location to a relative base, e.g. conf/proxies.xml
        if (!file.isAbsolute() && !baseLocation.startsWith("/"))
            return combine(baseLocation, location);
        // An absolute location is not normalized: after a symbolic link, ".." is the parent of the link's target
        final var path = (file.isAbsolute() ? file : FileUtil.getDirectoryPart(baseLocation).toPath().resolve(file).normalize()).toString();
        try {
            decodePath(path); // Opening the file would fail without naming it
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException("""
                    Invalid escape in the path of a file. Write a literal %% as %%25.

                    Parent path: %s
                    Child path: %s
                    """.formatted(baseLocation, location), e);
        }
        return path;
    }

    private static String combineInternal(URIFactory factory,String... locations) {
        if (locations.length < 2)
            throw new InvalidParameterException();

        if (locations.length > 2) {
            // lfold
            String[] l = new String[locations.length - 1];
            System.arraycopy(locations, 0, l, 0, locations.length - 1);
            return combine(factory,combine(factory,l), locations[locations.length - 1]);
        }

        return combineInternal2( factory, locations,locations[1], locations[0]);
    }

    /**
     * Matches a leading URI scheme followed by "/" or "\", e.g. "http://", "file:/" or "classpath:\".
     * Only the part before any path or query is considered, so a scheme appearing inside a query
     * parameter (e.g. "/foo?a=http://dummy") is not mistaken for the child's own scheme.
     */
    private static final Pattern SCHEME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*:[/\\\\]");

    /**
     * A file URI with a Windows drive in the place of the host, e.g. "file://C:/schemas/a.xsd".
     */
    private static final Pattern DRIVE_AS_HOST = Pattern.compile("^file://(?=[a-zA-Z]:/)");

    static boolean hasScheme(String location) {
        return SCHEME.matcher(location).find();
    }

    /**
     * A {@code kubernetes:} location has no slash after its scheme, so {@link #hasScheme} does not see it.
     */
    private static boolean isKubernetesLocation(String location) {
        return location.startsWith("kubernetes:");
    }

    private static String combineInternal2(URIFactory uriFactory, String[] locations, String relativeChild, String parent) {

        if (hasScheme(relativeChild) || isKubernetesLocation(relativeChild) || parent == null || parent.isEmpty())
            return relativeChild;

        // parent is file
        if (parent.startsWith("file:/")) {
            if (FileUtil.startsWithSlash(relativeChild)) {
                return convertPath2FilePathString(new File(relativeChild).getAbsolutePath());
            }
            try {
                // The child is still escaped, so a % in the decoded parent is escaped again
                return FileUtil.resolve(FileUtil.getDirectoryPart(URIUtil.pathFromFileURI(parent).replace("%", "%25")), relativeChild);
            } catch (URISyntaxException e) {
                throw new RuntimeException("Error combining: " + locations, e);
            }
        }

        // parent is http or classpath or internal
        if (parent.contains(":/")) {
            try {
                if (parent.startsWith("http") || parent.startsWith("classpath:") || parent.startsWith("internal:")) {
                    return uriFactory.create(parent).resolve(uriFactory.create(prepare4Uri(relativeChild)),uriFactory).toString();
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        // parent is absolute path
        if (parent.startsWith("/")) {
            try {
                return escapedPathFromFileURI(convertPath2FileURI(parent).resolve(encodePathCharactersForUri(relativeChild)));
            } catch (Exception e) {
                throw new ConfigurationException("""
                        Error resolving paths to resources. Check proxies.xml, OpenAPI, JSON/XSD Schema and WSDL documents for references.
                        
                        Parent path: %s
                        Child path: %s
                        """.formatted(parent, relativeChild));
            }
        }

        // assume file paths
        try {
            return new File(FileUtil.getDirectoryPart(parent), relativeChild).getCanonicalPath();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Prepares a path string to be used to construct a URI
     *
     * @param path
     * @return
     */
    protected static String prepare4Uri(String path) {
        path = path.replaceAll("\\\\", "/");
        return path.replaceAll(" ", "%20");
    }

    @Override
    public ResolverMap clone() {
        return new ResolverMap(this);
    }

    public void addSchemaResolver(SchemaResolver sr) {
        for (String schema : sr.getSchemas())
            addSchemaResolver(schema == null ? null : schema + ":", sr);
    }

    private void addSchemaResolver(String schema, SchemaResolver resolver) {
        for (int i = 0; i < count; i++)
            if (Objects.equal(schemas[i], schema)) {
                // schema already known: replace resolver
                resolvers[i] = resolver;
                return;
            }

        // increase array size
        if (++count > schemas.length) {
            String[] schemas2 = new String[schemas.length * 2];
            System.arraycopy(schemas, 0, schemas2, 0, schemas.length);
            schemas = schemas2;
            SchemaResolver[] resolvers2 = new SchemaResolver[resolvers.length * 2];
            System.arraycopy(resolvers, 0, resolvers2, 0, resolvers.length);
            resolvers = resolvers2;
        }

        // determine target index
        int newIndex = count - 1;
        if (newIndex > 0 && schemas[newIndex - 1] == null) {
            // move 'null' resolver to last index
            schemas[newIndex] = schemas[newIndex - 1];
            resolvers[newIndex] = resolvers[newIndex - 1];
            newIndex--;
        }

        // insert resolver
        schemas[newIndex] = schema;
        resolvers[newIndex] = resolver;
    }

    private SchemaResolver getSchemaResolver(String uri) {
        for (int i = 0; i < count; i++) {
            if (schemas[i] == null)
                return resolvers[i];
            if (uri.startsWith(schemas[i]))
                return resolvers[i];
        }
        throw new RuntimeException("No SchemaResolver defined for " + uri);
    }

    public void addRuleResolver(Router r) {
        addSchemaResolver(new RuleResolver(r));
    }

    public long getTimestamp(String uri) throws FileNotFoundException {
        return getSchemaResolver(uri).getTimestamp(uri);
    }

    public InputStream resolve(String uri) throws ResourceRetrievalException {
        return getSchemaResolver(uri).resolve(uri);
    }

    @Override
    public void observeChange(String uri, ExceptionThrowingConsumer<InputStream> consumer) throws ResourceRetrievalException {
        getSchemaResolver(uri).observeChange(uri, consumer);
    }

    public List<String> getChildren(String uri) throws FileNotFoundException {
        return getSchemaResolver(uri).getChildren(uri);
    }

    public HTTPSchemaResolver getHTTPSchemaResolver() {
        return (HTTPSchemaResolver) getSchemaResolver("http:");
    }

    public SchemaResolver getFileSchemaResolver() {
        return getSchemaResolver("file:");
    }

    /**
     * Turns "file://C:/schemas/a.xsd" into "file:///C:/schemas/a.xsd". {@link URI} reads the "C:" of the first form
     * as a host with an empty port and drops the colon when it resolves a relative reference.
     */
    private static String driveToPath(String uri) {
        return DRIVE_AS_HOST.matcher(uri).replaceFirst("file:///");
    }

    public LSResourceResolver toLSResourceResolver() {
        return (type, namespaceURI, publicId, systemId, baseURI) -> {
            if (systemId == null)
                return null;
            try {
                if (!systemId.contains("://"))
                    systemId = new URI(driveToPath(baseURI)).resolve(systemId).toString();
                return new LSInputImpl(publicId, systemId, resolve(systemId));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
    }


    public KubernetesSchemaResolver getKubernetesSchemaResolver() {
        return (KubernetesSchemaResolver) getSchemaResolver("kubernetes:");
    }

}
