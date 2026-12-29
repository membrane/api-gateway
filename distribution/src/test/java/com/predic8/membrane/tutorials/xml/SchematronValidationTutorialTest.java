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

package com.predic8.membrane.tutorials.xml;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static io.restassured.RestAssured.given;
import static io.restassured.http.ContentType.XML;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;

public class SchematronValidationTutorialTest extends AbstractXmlTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "55-Schematron-Validation.yaml";
    }

    @Test
    void validAnimalsPassValidation() throws IOException {
        // @formatter:off
        given()
            .contentType(XML)
            .body(readFileFromBaseDir("animals.xml"))
        .when()
            .post("http://localhost:2000")
        .then()
            .statusCode(200)
            .body(equalTo("Ok"));
        // @formatter:on
    }

    @Test
    void parrotWithFourLegsIsRejected() {
        // @formatter:off
        given()
            .contentType(XML)
            .body("<animals><animal species='parrot' legs='4'>Sunny</animal></animals>")
        .when()
            .post("http://localhost:2000")
        .then()
            .statusCode(400)
            .body(containsString("Sunny is a parrot and must have 2 legs."));
        // @formatter:on
    }
}
