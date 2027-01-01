/* Copyright 2024 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.apikey.stores;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.util.ConfigurationException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.AbstractMap.SimpleEntry;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static com.predic8.membrane.core.interceptor.apikey.ApiKeyUtils.readFile;
import static com.predic8.membrane.core.util.BeanDefinitionBasePathUtil.resolveBaseLocation;
import static java.util.Arrays.stream;
import static java.util.Optional.empty;
import static java.util.Optional.of;
import static java.util.stream.Collectors.toSet;

/**
 * @description Loads API keys and optional scopes from a text file. Each non-empty line must contain a key.
 * <ul>
 *   <li>Blank lines are ignored.</li>
 *   <li>A hash sign (<code> #</code>) starts a comment (line or end-of-line).</li>
 *   <li>Scopes can follow the key, separated by a colon. Multiple scopes are comma-separated.</li>
 * </ul>
 * <p>
 * Example file:
 * </p>
 * <pre>
 * # demo API keys
 * 123456                 # key without scopes
 * 7890:read,write        # key with two scopes
 *
 * # another valid key
 * abcd:admin
 * </pre>
 * @example See:
 * <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/api-keys/demo-keys.txt" target="_blank">
 * GitHub example file
 * </a>
 * @topic 3. Security and Validation
 */
@MCElement(name = "apiKeyFileStore")
public class ApiKeyFileStore implements ApiKeyStore {

    private static final Pattern INVISIBLE_AT_START_OR_END = Pattern.compile("^[\\p{Z}\\p{Cc}\\p{Cf}]+|[\\p{Z}\\p{Cc}\\p{Cf}]+$");

    private String location;
    private Map<String, Optional<Set<String>>> scopes;

    @Override
    public void init(Router router) {
        try {
            scopes = readKeyData(readFile(location, router.getResolverMap(), resolveBaseLocation(this, router)));
        } catch (ConfigurationException | UncheckedIOException e) {
            throw new ConfigurationException("Failed to read API key file %s: %s".formatted(location, e.getMessage()));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static Map<String, Optional<Set<String>>> readKeyData(Stream<String> lines) throws IOException {
        final var keys = new HashMap<String, Optional<Set<String>>>();
        var lineNumber = 0;
        for (final var line : (Iterable<String>) lines::iterator) {
            lineNumber++;
            final var content = stripInvisible(extractKeyBeforeHash(line));
            if (content.isEmpty())
                continue;
            final var entry = parseLine(content);
            // The messages must not contain the line, because it may contain a key
            if (entry.getKey().isEmpty())
                throw new ConfigurationException("Line %d has no key before the colon.".formatted(lineNumber));
            if (keys.putIfAbsent(entry.getKey(), entry.getValue()) != null)
                throw new ConfigurationException("Line %d contains a key that is already defined above.".formatted(lineNumber));
        }
        return keys;
    }

    static String extractKeyBeforeHash(String line) {
        return line.split("#", 2)[0];
    }

    static SimpleEntry<String, Optional<Set<String>>> parseLine(String line) {
        List<String> parts = getParts(line);
        return new SimpleEntry<>(parts.getFirst(), getValue(parts));
    }

    private static List<String> getParts(String line) {
        return stream(line.split(":", 2)).map(ApiKeyFileStore::stripInvisible).toList();
    }

    /**
     * Unlike {@link String#trim()} and {@link String#strip()} also removes a byte order mark, no-break and zero-width spaces.
     */
    private static String stripInvisible(String s) {
        return INVISIBLE_AT_START_OR_END.matcher(s).replaceAll("");
    }

    private static Optional<Set<String>> getValue(List<String> parts) {
        return (parts.size() > 1 && !parts.get(1).isEmpty()) ? of(parseValues(parts.get(1))) : empty();
    }

    static Set<String> parseValues(String valuesPart) {
        return stream(valuesPart.split(","))
                .map(String::trim)
                .collect(toSet());
    }

    @Override
    public Optional<Set<String>> getScopes(String key) throws UnauthorizedApiKeyException {
        if (scopes.containsKey(key)) {
            return scopes.get(key);
        } else {
            throw new UnauthorizedApiKeyException();
        }
    }

    /**
     * @description Path or URL to the API key file. Can point to local files or classpath resources.
     * @example classpath:demo-keys.txt
     */
    @MCAttribute
    public void setLocation(String location) {
        this.location = location;
    }

    public String getLocation() {
        return this.location;
    }
}
