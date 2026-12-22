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

package com.predic8.membrane.tutorials.extending_membrane;

import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.matchesPattern;

class StatusPageInterceptorTutorialTest extends AbstractExtendingMembraneTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "12-Status-Page-Interceptor.yaml";
    }

    @Test
    void listsAllApis() {
        // @formatter:off
        given()
        .when()
            .get(LOCALHOST_2000 + "/status")
        .then()
            .statusCode(200)
            .contentType("application/json")
            .header("X-Duration", matchesPattern("\\d+ ms"))
            .body("uptimeSeconds", greaterThanOrEqualTo(0))
            .body("apis", contains("Status API", "Shop API"));
        // @formatter:on
    }
}
