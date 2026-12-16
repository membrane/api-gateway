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
package com.predic8.membrane.servlet;

import com.predic8.membrane.core.resolver.ResourceRetrievalException;
import jakarta.servlet.ServletContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FileSchemaWebAppResolverTest {

    /**
     * The resource paths the resolver asked the servlet context for.
     */
    private final List<String> requested = new ArrayList<>();

    private final FileSchemaWebAppResolver resolver = new FileSchemaWebAppResolver(servletContext());

    @ParameterizedTest
    @CsvSource({
            "file:/WEB-INF/a%23b.txt,  /WEB-INF/a#b.txt",
            "file:/WEB-INF/a%3Fb.txt,  /WEB-INF/a?b.txt",
            "/WEB-INF/a%2Bb.txt,       /WEB-INF/a+b.txt",
            "/WEB-INF/a+b.txt,         /WEB-INF/a+b.txt",
            "/WEB-INF/a%20b.txt,       /WEB-INF/a b.txt",
            "/WEB-INF/a%2541.txt,      /WEB-INF/a%41.txt",
            "/WEB-INF/caf%C3%A9.txt,   /WEB-INF/café.txt",
            "/WEB-INF/proxies.xml,     /WEB-INF/proxies.xml",
    })
    void locationIsDecodedOnce(String location, String resourcePath) throws Exception {
        resolve(location);
        assertEquals(List.of(resourcePath), requested);
    }

    @Test
    void malformedEscapeIsNotFound() {
        assertThrows(ResourceRetrievalException.class, () -> resolver.resolve("/WEB-INF/a%zz.txt"));
        assertEquals(List.of(), requested);
    }

    private void resolve(String location) throws Exception {
        try (final var ignored = resolver.resolve(location)) {
            // only the requested path matters
        }
    }

    /**
     * A servlet context that has every resource and records the paths asked for.
     */
    private ServletContext servletContext() {
        return (ServletContext) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ServletContext.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("getResourceAsStream"))
                        throw new UnsupportedOperationException(method.getName());
                    requested.add((String) args[0]);
                    return (InputStream) new ByteArrayInputStream(new byte[0]);
                });
    }
}
