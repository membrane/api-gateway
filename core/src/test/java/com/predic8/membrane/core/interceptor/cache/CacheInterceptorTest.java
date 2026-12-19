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

package com.predic8.membrane.core.interceptor.cache;

import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.cache.CacheInterceptor.FileStore;
import com.predic8.membrane.core.interceptor.cache.CacheInterceptor.InMemoryStore;
import com.predic8.membrane.core.util.ConfigurationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.test.TestAppender.captureLog;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CacheInterceptorTest {

    private CacheInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new CacheInterceptor();
        interceptor.setStore(new InMemoryStore());
    }

    @Test
    void uncacheableRequestWarningDoesNotLogHeaderValues() throws Exception {
        final var exc = get("/foo?token=secret-query")
                .header("Authorization", "Bearer secret-token")
                .header("Unsupported", "value")
                .buildExchange();
        exc.getDestinations().add("http://localhost/foo");

        final var log = captureLog(() -> interceptor.handleRequest(exc));

        assertTrue(log.contains("'Unsupported' header"), log.getMessages().toString());
        assertFalse(log.contains("secret"), log.getMessages().toString());
    }

    @Test
    void uncacheableResponseWarningDoesNotLogHeaderValues() throws Exception {
        final var exc = get("/foo").buildExchange();
        exc.getDestinations().add("http://localhost/foo");
        exc.setResponse(Response.ok().header("Set-Cookie", "SESSION=secret-cookie").header("Unsupported", "value").build());

        final var log = captureLog(() -> interceptor.handleResponse(exc));

        assertTrue(log.contains("'Unsupported' header"), log.getMessages().toString());
        assertFalse(log.contains("secret"), log.getMessages().toString());
    }

    /**
     * The directory is the one the file resolver would open for the combined location, whichever form
     * {@code combine()} returns for the base location.
     */
    @Test
    void fileStoreDirIsResolvedAgainstEveryBaseLocationForm(@TempDir Path tempDir) throws IOException {
        // A file path location resolves to its canonical form, which on Windows expands 8.3 short names
        // such as RUNNER~1 that the temp directory may contain.
        final var dir = tempDir.toRealPath();
        final var config = dir.resolve("apis.yaml");
        for (final var base : List.of(config.toString(), config.toUri().toString())) {
            assertEquals(dir.resolve("cache"), initFileStore("cache", base), base);
            assertEquals(dir.resolve("cache v1"), initFileStore("cache v1", base), base);
            assertEquals(dir.resolve("cache+v1"), initFileStore("cache+v1", base), base);
            assertEquals(dir.resolve("cache-v1"), initFileStore("cache%2Dv1", base), base);
        }
    }

    /**
     * With {@code retryInit}, a failed API is initialized again with the same interceptors, so the store
     * resolves its configured {@code dir} a second time.
     */
    @Test
    void fileStoreDirIsResolvedAlikeOnRepeatedInit(@TempDir Path tempDir) throws IOException {
        final var dir = tempDir.toRealPath();
        final var store = new FileStore();
        store.setDir("cache%25v1");
        final var base = dir.resolve("apis.yaml").toString();
        store.init(null, base);
        store.init(null, base);
        assertEquals(dir.resolve("cache%v1"), store.getDirectory());
        assertEquals("cache%25v1", store.getDir());
    }

    @Test
    void fileStoreDirMustBeLocal() {
        assertThrows(ConfigurationException.class, () -> initFileStore("cache", "classpath:/conf/apis.yaml"));
    }

    private static Path initFileStore(String dir, String baseLocation) {
        final var store = new FileStore();
        store.setDir(dir);
        store.init(null, baseLocation);
        final var path = store.getDirectory();
        assertTrue(Files.isDirectory(path), path.toString());
        return path;
    }
}
