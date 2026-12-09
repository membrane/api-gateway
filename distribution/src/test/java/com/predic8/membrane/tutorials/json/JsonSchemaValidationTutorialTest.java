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

package com.predic8.membrane.tutorials.json;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.predic8.membrane.core.http.MimeType.APPLICATION_PROBLEM_JSON;
import static io.restassured.RestAssured.given;
import static io.restassured.http.ContentType.JSON;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItems;

class JsonSchemaValidationTutorialTest extends AbstractJsonTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "60-JSON-Schema-Validation.yaml";
    }

    @Test
    void orderIsValid() throws IOException {
        // @formatter:off
        given()
            .body(readFileFromBaseDir("order.json"))
            .contentType(JSON)
        .when()
            .post("http://localhost:2000")
        .then()
            .statusCode(200);
        // @formatter:on
    }

    @Test
    void invalidOrderIsRejected() throws IOException {
        // @formatter:off
        given()
            .body(readFileFromBaseDir("order-invalid.json"))
            .contentType(JSON)
        .when()
            .post("http://localhost:2000")
        .then()
            .statusCode(400)
            .contentType(APPLICATION_PROBLEM_JSON)
            .body("title", equalTo("JSON validation failed"))
            .body("errors.pointer", hasItems(
                "/properties/id/type",
                "/properties/items/items/properties/quantity/minimum",
                "/properties/items/items/required"))
            .body("errors.find { it.keyword == 'required' }.details.property", equalTo("price"));
        // @formatter:on
    }
}
