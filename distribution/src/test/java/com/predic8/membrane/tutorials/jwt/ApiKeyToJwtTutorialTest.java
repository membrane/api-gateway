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

package com.predic8.membrane.tutorials.jwt;

import io.restassured.path.json.JsonPath;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.restassured.RestAssured.given;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Base64.getUrlDecoder;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class ApiKeyToJwtTutorialTest extends AbstractJwtTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "40-API-Key-to-JWT.yaml";
    }

    @Test
    void exchangesApiKeyForTokenWithScopesOfTheKey() {
        // @formatter:off
        final var token =
        given()
            .header("X-Api-Key", "123456")
        .when()
            .get("http://localhost:2000")
        .then()
            .statusCode(200)
        .extract().asString().trim();
        // @formatter:on

        final var claims = new JsonPath(new String(getUrlDecoder().decode(token.split("\\.")[1]), UTF_8));
        assertEquals("finance-app", claims.getString("sub"));
        assertEquals("demo-resource", claims.getString("aud"));
        assertEquals(List.of("finance"), claims.getList("scope"));
    }

    @Test
    void requiresApiKey() {
        // @formatter:off
        given()
        .when()
            .get("http://localhost:2000")
        .then()
            .statusCode(401);
        // @formatter:on
    }

    @Test
    void rejectsInvalidApiKey() {
        // @formatter:off
        given()
            .header("X-Api-Key", "98765")
        .when()
            .get("http://localhost:2000")
        .then()
            .statusCode(403)
            .body(containsString("The provided API key is invalid."));
        // @formatter:on
    }
}
