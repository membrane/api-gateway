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

package com.predic8.membrane.tutorials.misc;

import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.get;
import static org.junit.jupiter.api.Assertions.*;

public class ApiTestingGreasingTutorialTest extends AbstractMiscTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "10-API-Testing-Greasing.yaml";
    }

    /**
     * Not flaky despite the random rate: with rate 0.6, the probability that none of
     * 100 responses is greased is 0.4^100, about 1.6 * 10^-40.
     */
    @Test
    void greasesResponses() {
        for (var i = 0; i < 100; i++) {
            final var response = get("http://localhost:2000");
            assertEquals(200, response.statusCode());
            if (response.header("X-Grease") != null) {
                assertEquals("JSON fields shuffled, Added random JSON fields", response.header("X-Grease"));
                assertNotNull(response.path("grease"));
                return;
            }
        }
        fail("None of 100 responses was greased");
    }
}
