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

package com.predic8.membrane.core.resolver;

import com.predic8.membrane.core.transport.http.HostColonPort;
import com.predic8.membrane.core.util.functionalInterfaces.ExceptionThrowingConsumer;

import java.io.FileNotFoundException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.util.URIValidationUtil.isValidHostFieldValue;
import static com.predic8.membrane.core.util.URLUtil.getSchemeAndAuthority;
import static java.util.Locale.ROOT;

/**
 * Resolves HTTP(S) URLs on a set of origins (scheme, host and port) with a resolver of its own, for example one that
 * sends credentials, and every other HTTP(S) URL with a fallback resolver.
 * <p>
 * Origins are compared as {@link com.predic8.membrane.core.transport.http.HttpClient} parses its destination. A URL
 * with anything else than host and port in its authority, e.g. user info, has no origin: a proxy gets the complete URL
 * and may read another host from it than the client. Plain HTTP is a different origin than HTTPS on the same host.
 */
public class OriginScopedSchemaResolver implements SchemaResolver {

    /**
     * A configured origin: scheme, host and an optional port, at most followed by a slash. No user info, path,
     * query or fragment.
     */
    private static final Pattern ORIGIN = Pattern.compile("https?://(\\[[^]/]+]|[^\\[\\]:/?#@]+)(:\\d{1,5})?/?");

    private final Set<HostColonPort> origins;
    private final SchemaResolver originResolver;
    private final SchemaResolver otherOriginsResolver;

    private OriginScopedSchemaResolver(Set<HostColonPort> origins, SchemaResolver originResolver, SchemaResolver otherOriginsResolver) {
        this.origins = Set.copyOf(origins);
        this.originResolver = originResolver;
        this.otherOriginsResolver = otherOriginsResolver;
    }

    /**
     * @param url                  URL whose origin {@code originResolver} is used for, e.g. the location of a WSDL.
     *                             May be a location without an origin, e.g. a file.
     * @param additionalOrigins    further origins for {@code originResolver}, each as accepted by {@link #parseOrigin}.
     * @param originResolver       resolves URLs on the origin of {@code url} and on {@code additionalOrigins}.
     * @param otherOriginsResolver resolves all other HTTP(S) URLs.
     */
    public static OriginScopedSchemaResolver create(String url, Collection<String> additionalOrigins,
                                                    SchemaResolver originResolver, SchemaResolver otherOriginsResolver) {
        final var origins = new HashSet<HostColonPort>();
        originOf(url).ifPresent(origins::add);
        additionalOrigins.forEach(origin -> origins.add(parseOrigin(origin)));
        return new OriginScopedSchemaResolver(origins, originResolver, otherOriginsResolver);
    }

    /**
     * Parses an origin like {@code https://schemas.example.com} or {@code http://localhost:8080}.
     *
     * @throws IllegalArgumentException if {@code origin} is not an HTTP(S) origin, e.g. because it has a path.
     */
    public static HostColonPort parseOrigin(String origin) {
        if (origin == null || !ORIGIN.matcher(origin).matches())
            throw new IllegalArgumentException("'%s' is not an origin like https://example.com or http://example.com:8080.".formatted(origin));
        return originOf(origin).orElseThrow(() -> new IllegalArgumentException("'%s' is not a valid origin.".formatted(origin)));
    }

    @Override
    public List<String> getSchemas() {
        return List.of("http", "https");
    }

    @Override
    public InputStream resolve(String url) throws ResourceRetrievalException {
        return resolverFor(url).resolve(url);
    }

    @Override
    public void observeChange(String url, ExceptionThrowingConsumer<InputStream> consumer) throws ResourceRetrievalException {
        resolverFor(url).observeChange(url, consumer);
    }

    @Override
    public List<String> getChildren(String url) throws FileNotFoundException {
        return resolverFor(url).getChildren(url);
    }

    @Override
    public long getTimestamp(String url) throws FileNotFoundException {
        return resolverFor(url).getTimestamp(url);
    }

    SchemaResolver resolverFor(String url) {
        return originOf(url).filter(origins::contains).isPresent() ? originResolver : otherOriginsResolver;
    }

    private static Optional<HostColonPort> originOf(String url) {
        if (url == null)
            return Optional.empty();
        try {
            final var hcp = HostColonPort.parse(url);
            final var schemeAndAuthority = getSchemeAndAuthority(url);
            if (!isValidHostFieldValue(schemeAndAuthority.substring(schemeAndAuthority.indexOf("://") + 3)))
                return Optional.empty();
            return Optional.of(new HostColonPort(hcp.useSSL(), hcp.host().toLowerCase(ROOT), hcp.port()));
        } catch (MalformedURLException | NumberFormatException e) {
            return Optional.empty();
        }
    }
}
