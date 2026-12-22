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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OriginScopedSchemaResolverTest {

    static final HTTPSchemaResolver ORIGIN = new HTTPSchemaResolver(null);
    static final HTTPSchemaResolver OTHER = new HTTPSchemaResolver(null);

    static final OriginScopedSchemaResolver resolver = OriginScopedSchemaResolver
            .create("https://wsdl.example.com/service?wsdl", List.of(), ORIGIN, OTHER);

    @ParameterizedTest
    @ValueSource(strings = {
            "https://wsdl.example.com/types.xsd",
            "https://wsdl.example.com:443/types.xsd",
            "https://WSDL.Example.COM/types.xsd",
            "https://wsdl.example.com/other/path/types.xsd?xsd=1",
    })
    void sameOrigin(String url) {
        assertSame(ORIGIN, resolver.resolverFor(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://wsdl.example.com/types.xsd",
            "http://wsdl.example.com:443/types.xsd",
            "https://wsdl.example.com:8443/types.xsd",
            "https://other.example.org/types.xsd",
            "https://wsdl.example.com@other.example.org/types.xsd",
            "https://wsdl.example.com.other.example.org/types.xsd",
            "https://other.example.org/https://wsdl.example.com/types.xsd",
            "https://other.example.org#https://wsdl.example.com/",
            "HTTPS://wsdl.example.com/types.xsd",
            "not a url",
    })
    void otherOrigin(String url) {
        assertSame(OTHER, resolver.resolverFor(url));
    }

    @Test
    void anHttpWsdlDoesNotCoverHttps() {
        final var httpResolver = OriginScopedSchemaResolver.create("http://wsdl.example.com/service?wsdl", List.of(), ORIGIN, OTHER);
        assertSame(ORIGIN, httpResolver.resolverFor("http://wsdl.example.com:80/a.xsd"));
        assertSame(OTHER, httpResolver.resolverFor("https://wsdl.example.com/a.xsd"));
    }

    /**
     * A plain HTTP proxy gets the complete URL and may connect to another host than the one in front of the port.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "http://wsdl.example.com:80@other.example.org/types.xsd",
            "http://wsdl.example.com:80\\@other.example.org/types.xsd",
            "http://wsdl.example.com:80.other.example.org/types.xsd",
    })
    void textAfterThePortIsNotTheOrigin(String url) {
        assertSame(OTHER, OriginScopedSchemaResolver.create("http://wsdl.example.com/service?wsdl", List.of(), ORIGIN, OTHER).resolverFor(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {"classpath:/service.wsdl", "file:/service.wsdl", "service.wsdl", "internal://api/service.wsdl"})
    void noOriginForNonHttpLocations(String location) {
        assertSame(OTHER, OriginScopedSchemaResolver.create(location, List.of(), ORIGIN, OTHER).resolverFor("https://schemas.example.com/a.xsd"));
    }

    @Test
    void additionalOrigins() {
        final var withAdditional = OriginScopedSchemaResolver.create("https://wsdl.example.com/service?wsdl",
                List.of("https://schemas.example.com", "http://localhost:8080/"), ORIGIN, OTHER);
        assertSame(ORIGIN, withAdditional.resolverFor("https://wsdl.example.com/a.xsd"));
        assertSame(ORIGIN, withAdditional.resolverFor("https://schemas.example.com/a.xsd"));
        assertSame(ORIGIN, withAdditional.resolverFor("https://Schemas.example.com:443/a/b.xsd"));
        assertSame(ORIGIN, withAdditional.resolverFor("http://localhost:8080/a.xsd"));
        assertSame(OTHER, withAdditional.resolverFor("http://schemas.example.com/a.xsd"));
        assertSame(OTHER, withAdditional.resolverFor("http://localhost/a.xsd"));
        assertSame(OTHER, withAdditional.resolverFor("https://other.example.org/a.xsd"));
    }

    @Test
    void additionalOriginsWithoutAnHttpWsdl() {
        final var fromFile = OriginScopedSchemaResolver.create("file:/service.wsdl",
                List.of("https://schemas.example.com"), ORIGIN, OTHER);
        assertSame(ORIGIN, fromFile.resolverFor("https://schemas.example.com/a.xsd"));
        assertSame(OTHER, fromFile.resolverFor("https://other.example.org/a.xsd"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://schemas.example.com",
            "https://schemas.example.com/",
            "http://localhost:8080",
            "https://[::1]:8443",
    })
    void validOrigins(String origin) {
        OriginScopedSchemaResolver.parseOrigin(origin);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "schemas.example.com",
            "ftp://schemas.example.com",
            "https://schemas.example.com/schemas",
            "https://schemas.example.com?x=1",
            "https://schemas.example.com#x",
            "https://user@schemas.example.com",
            "https://schemas.example.com:",
            "https://",
            "*",
            "",
    })
    void invalidOrigins(String origin) {
        assertThrows(IllegalArgumentException.class, () -> OriginScopedSchemaResolver.parseOrigin(origin));
    }
}
