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

package com.predic8.membrane.tutorials.operation;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static io.restassured.RestAssured.given;
import static java.lang.System.nanoTime;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.hamcrest.CoreMatchers.containsString;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Verifies tutorial step 65-Record-Messages-In-Files.yaml: fileExchangeStore writes the request
 * and the response of every call into a day folder below <code>exchanges</code>.
 */
public class RecordMessagesInFilesTutorialTest extends AbstractOperationTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "65-Record-Messages-In-Files.yaml";
    }

    @Test
    void writesRequestAndResponseToFiles() throws Exception {
        // @formatter:off
        given()
        .when()
            .get("http://localhost:2000")
        .then()
            .statusCode(200)
            .body(containsString("apibin"));
        // @formatter:on

        final var exchanges = baseDir.toPath().resolve("exchanges");
        waitForFile(exchanges, "-Request.msg", "GET / HTTP/1.1");
        waitForFile(exchanges, "-Response.msg", "HTTP/1.1 200 OK", "Content-Type: application/json", "\"api\": \"apibin\"");
    }

    /**
     * The files are written once the body is complete, which can be shortly after the
     * client has received the response.
     */
    private static void waitForFile(Path dir, String suffix, String... parts) throws Exception {
        final var deadline = nanoTime() + SECONDS.toNanos(10);
        while (nanoTime() < deadline) {
            if (Files.isDirectory(dir) && containsFile(dir, suffix, parts))
                return;
            Thread.sleep(100);
        }
        fail("No *%s containing %s below %s".formatted(suffix, Arrays.toString(parts), dir));
    }

    private static boolean containsFile(Path dir, String suffix, String... parts) throws IOException {
        try (final var files = Files.walk(dir)) {
            return files.filter(f -> f.getFileName().toString().endsWith(suffix))
                    .map(RecordMessagesInFilesTutorialTest::read)
                    .anyMatch(content -> Arrays.stream(parts).allMatch(content::contains));
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
