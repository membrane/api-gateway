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

public class CustomErrorMessagesTutorialTest extends AbstractErrorHandlingTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "30-Custom-Error-Messages.yaml";
    }

    @Test
    void invalidJsonReturnsCustomMessage() {
        // @formatter:off
        given()
            .contentType(JSON)
            .body("{\"a\":}")
        .when()
            .post(LOCALHOST_2000)
        .then()
            .statusCode(400)
            .contentType(JSON)
            .body("error", equalTo("The request was rejected."))
            .body("status", equalTo(400));
        // @formatter:on
    }

    @Test
    void validJsonIsAccepted() {
        // @formatter:off
        given()
            .contentType(JSON)
            .body("{\"a\":1}")
        .when()
            .post(LOCALHOST_2000)
        .then()
            .statusCode(200)
            .body("a", equalTo(1));
        // @formatter:on
    }
}
