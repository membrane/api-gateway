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

package com.predic8.membrane.tutorials.security;

import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class PaddingHeaderTutorialTest extends AbstractSecurityTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "80-Padding-Header.yaml";
    }

    @Test
    void paddingLengthVariesWhileBodyStaysTheSame() {
        final var lengths = new HashSet<Integer>();
        for (int i = 0; i < 20; i++)
            lengths.add(getPadding().length());
        assertTrue(lengths.size() > 1, "X-Padding always had the same length: " + lengths);
    }

    private static String getPadding() {
        // @formatter:off
        return given()
        .when()
            .get("http://localhost:2000")
        .then()
            .statusCode(200)
            .header("X-Padding", notNullValue())
            .body(equalTo("Same body every time"))
            .extract().header("X-Padding");
        // @formatter:on
    }
}
