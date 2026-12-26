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

package com.predic8.membrane.tutorials.error_handling;

import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static io.restassured.http.ContentType.JSON;
import static org.hamcrest.Matchers.equalTo;

public class BackendErrorsTutorialTest extends AbstractErrorHandlingTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "50-Backend-Errors.yaml";
    }

    @Test
    void internalServerError() {
        assertError(500, "The backend reported an error.");
    }

    @Test
    void notFound() {
        assertError(404, "The resource does not exist.");
    }

    @Test
    void successIsUnchanged() {
        // @formatter:off
        given()
        .when()
            .get(LOCALHOST_2000)
        .then()
            .statusCode(200)
            .body("api", equalTo("apibin"));
        // @formatter:on
    }

    private static void assertError(int status, String message) {
        // @formatter:off
        given()
        .when()
            .get(LOCALHOST_2000 + "/?status=" + status)
        .then()
            .statusCode(status)
            .contentType(JSON)
            .body("status", equalTo(status))
            .body("message", equalTo(message));
        // @formatter:on
    }
}
