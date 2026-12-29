/* Copyright 2021 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.proxies;

import com.predic8.membrane.core.config.*;
import com.predic8.membrane.core.interceptor.flow.*;
import com.predic8.membrane.core.interceptor.lang.*;
import com.predic8.membrane.core.openapi.serviceproxy.*;
import com.predic8.membrane.core.router.*;
import org.hamcrest.*;
import org.junit.jupiter.api.*;

import static com.predic8.membrane.core.http.MimeType.*;
import static io.restassured.RestAssured.*;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

class ServiceProxyTest {

    private static Router router;

    @BeforeAll
    static void setup() throws Exception {
        router = new TestRouter();
        var proxyWithOutTarget = new APIProxy() {{
            key = new APIProxyKey(2000);
        }};
        router.add(proxyAnsweringWithItsProperties());
        router.add(proxyWithOutTarget);
        router.start();
    }

    private static APIProxy proxyAnsweringWithItsProperties() {
        final var setProperty = new SetPropertyInterceptor();
        setProperty.setFieldName("user");
        setProperty.setValue("alice");
        final var setBody = new SetBodyInterceptor();
        setBody.setValue("${toJSON(property)}");
        final var api = new APIProxy();
        api.setKey(new APIProxyKey(2000));
        api.setPath(new Path(false, "/properties"));
        api.getFlow().add(setProperty);
        api.getFlow().add(setBody);
        api.getFlow().add(new ReturnInterceptor());
        return api;
    }

    @AfterAll
    static void shutdown() {
        router.stop();
    }

    @Test
    void foo() {
        // @formatter:off
        when()
            .get("http://localhost:2000/foo")
        .then()
            .log().ifValidationFails()
            .statusCode(500)
            .contentType(APPLICATION_PROBLEM_JSON)
            .body("type", equalTo("https://membrane-api.io/problems/internal"))
            .body("url", equalTo("/foo"))
            .body("detail", Matchers.containsString("target"));
        // @formatter:on
    }
    
    /**
     * That the target is missing is no property the flow can see.
     */
    @Test
    void propertiesOfAFlowWithoutTarget() {
        // @formatter:off
        when()
            .get("http://localhost:2000/properties")
        .then()
            .log().ifValidationFails()
            .statusCode(200)
            .body(equalTo("{\"user\":\"alice\"}"));
        // @formatter:on
    }

    @Test
    void getNameDefault() {
        assertEquals("0.0.0.0:80", new ServiceProxy().getName());
    }

    @Test
    void getName() {
        var sp = new ServiceProxy();
        sp.setIp("127.0.0.1");
        sp.setPort(8080);
        sp.setMethod("PUT");
        sp.setPath(new Path(false,"/foo"));
        assertEquals("0.0.0.0:8080 PUT /foo", sp.getName());
    }
}