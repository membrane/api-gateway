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

import java.io.IOException;

import static com.predic8.membrane.core.http.MimeType.TEXT_XML;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

public class SOAPFaultsTutorialTest extends AbstractErrorHandlingTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "60-SOAP-Faults.yaml";
    }

    @Test
    void faultBecomesError() throws IOException {
        // @formatter:off
        given()
            .contentType(TEXT_XML)
            .body(readFileFromBaseDir("unknown-city.soap.xml"))
        .when()
            .post(LOCALHOST_2000)
        .then()
            .statusCode(500)
            .statusLine("HTTP/1.1 500 Internal Server Error")
            .body("error", equalTo("Not Found"));
        // @formatter:on
    }

    @Test
    void responseWithoutFaultIsUnchanged() throws IOException {
        // @formatter:off
        given()
            .contentType(TEXT_XML)
            .body(readFileFromBaseDir("city.soap.xml"))
        .when()
            .post(LOCALHOST_2000)
        .then()
            .statusCode(200)
            .body("Envelope.Body.getCityResponse.country", equalTo("India"));
        // @formatter:on
    }
}
