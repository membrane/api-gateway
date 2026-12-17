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

import java.io.IOException;

import static com.predic8.membrane.core.resolver.ResolverMap.combine;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ClasspathSchemaResolverTest {

    private static final String DIR = "classpath:/webserver-encoded-names/";

    private final ClasspathSchemaResolver resolver = new ClasspathSchemaResolver();

    @Test
    void spaceInCombinedLocationIsDecoded() throws Exception {
        final var location = combine(DIR, "a b.txt");
        assertEquals(DIR + "a%20b.txt", location);
        assertEquals("space", read(location));
    }

    @Test
    void escapedPercentIsDecodedOnce() throws Exception {
        final var location = combine(DIR, "a%2541.txt");
        assertEquals(DIR + "a%2541.txt", location);
        assertEquals("percent-41", read(location));
    }

    @Test
    void escapedLetterIsDecoded() throws Exception {
        assertEquals("letter-a", read(DIR + "a%41.txt"));
    }

    @Test
    void plusIsKept() throws Exception {
        assertEquals("plus", read(DIR + "a+b.txt"));
        assertEquals("plus", read(DIR + "a%2Bb.txt"));
    }

    @Test
    void malformedEscapeIsNotFound() {
        assertThrows(ResourceRetrievalException.class, () -> resolver.resolve(DIR + "a%zz.txt"));
    }

    private String read(String location) throws IOException {
        try (final var in = resolver.resolve(location)) {
            return new String(in.readAllBytes(), UTF_8);
        }
    }
}
