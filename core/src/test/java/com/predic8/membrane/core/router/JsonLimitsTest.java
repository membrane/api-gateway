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

package com.predic8.membrane.core.router;

import com.fasterxml.jackson.core.*;
import com.predic8.membrane.annot.yaml.*;
import com.predic8.membrane.core.util.*;
import com.predic8.membrane.core.util.json.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.*;

import java.nio.file.*;

import static com.predic8.membrane.core.router.YamlRouterBootstrap.*;
import static org.junit.jupiter.api.Assertions.*;

class JsonLimitsTest {

    private static final String API = """
            ---
            internal:
              name: dummy
              target:
                url: https://example.com
            """;

    @TempDir
    Path tempDir;

    @AfterEach
    void resetLimits() {
        JsonReadLimits.reset();
    }

    @Test
    void appliedOnInitNotOnLoad() throws Exception {
        final var router = new DefaultRouter();
        try {
            loadIntoRouter(router, config("""
                    configuration:
                      jsonLimits:
                        maxStringLength: 5
                        maxDepth: 3
                    """));
            // Reload validation loads a configuration without init(); that must not change the running limits.
            assertSame(StreamReadConstraints.defaults(), JsonReadLimits.constraints());

            router.init();
            assertEquals(5, JsonReadLimits.constraints().getMaxStringLength());
            assertEquals(3, JsonReadLimits.constraints().getMaxNestingDepth());
        } finally {
            router.stop();
        }
    }

    @Test
    void onlyOneLimitSet() throws Exception {
        final var router = new DefaultRouter();
        try {
            loadIntoRouter(router, config("""
                    configuration:
                      jsonLimits:
                        maxStringLength: 30000000
                    """));
            router.init();
            assertEquals(30_000_000, JsonReadLimits.constraints().getMaxStringLength());
            assertEquals(StreamReadConstraints.DEFAULT_MAX_DEPTH, JsonReadLimits.constraints().getMaxNestingDepth());
        } finally {
            router.stop();
        }
    }

    @Test
    void withoutJsonLimitsDefaultsApply() throws Exception {
        final var limits = new JsonLimits();
        limits.setMaxStringLength(5);
        JsonReadLimits.apply(limits);

        final var router = new DefaultRouter();
        try {
            loadIntoRouter(router, config("""
                    configuration:
                      hotDeploy: false
                    """));
            router.init();
            assertSame(StreamReadConstraints.defaults(), JsonReadLimits.constraints());
        } finally {
            router.stop();
        }
    }

    @Test
    void zeroIsRejected() throws Exception {
        final var config = config("""
                configuration:
                  jsonLimits:
                    maxDepth: 0
                """);
        final var e = assertThrows(ConfigurationParsingException.class, () -> loadIntoRouter(new DefaultRouter(), config));
        assertTrue(e.getMessage().contains("maxDepth must be at least 1, but is 0"), e.getMessage());
    }

    @Test
    void negativeIsRejected() {
        assertThrows(ConfigurationException.class, () -> new JsonLimits().setMaxStringLength(-1));
    }

    private String config(String configuration) throws Exception {
        final var file = tempDir.resolve("apis.yaml");
        Files.writeString(file, configuration + API);
        return file.toString();
    }
}
