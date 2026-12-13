/* Copyright 2025 predic8 GmbH, www.predic8.com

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

import com.predic8.membrane.*;
import com.predic8.membrane.annot.yaml.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.flow.*;
import com.predic8.membrane.core.interceptor.lang.*;
import com.predic8.membrane.core.openapi.serviceproxy.*;
import com.predic8.membrane.core.proxies.AbstractServiceProxy.*;
import com.predic8.membrane.core.router.*;
import org.jetbrains.annotations.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.io.*;
import java.nio.file.*;

import static com.predic8.membrane.core.http.Request.METHOD_POST;
import static com.predic8.membrane.core.interceptor.flow.invocation.FlowTestInterceptors.*;
import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadIntoRouter;
import static io.restassured.RestAssured.*;
import static org.junit.jupiter.api.Assertions.*;

@SuppressWarnings("UastIncorrectHttpHeaderInspection")
class AbstractServiceProxyTest extends AbstractTestWithRouter {

    @Test
    void getToPost() throws IOException {
        router.add(getBackend());
        router.add(getAPI());
        router.start();

        given()
            .get("http://localhost:2000")
        .then()
            .statusCode(200)
            .header("X-Called-Method", METHOD_POST);
    }

    private static @NotNull AbstractServiceProxy getAPI() {
        var proxy = new AbstractServiceProxy() {};
        proxy.setKey(new ServiceProxyKey(2000));
        proxy.getFlow().add(A);

        var target = new Target() {};
        target.setMethod(METHOD_POST);
        target.setHost("localhost");
        target.setPort(2010);

        proxy.setTarget(target);
        return proxy;
    }

    private static @NotNull APIProxy getBackend() {
        var p = new APIProxy();
        p.key = new APIProxyKey(2010);
        var sh = new SetHeaderInterceptor();
        sh.setFieldName("X-Called-Method");
        sh.setValue("${method}");
        p.getFlow().add(sh);
        p.getFlow().add(new ReturnInterceptor());
        return p;
    }

    @Test
    @DisplayName("Startup label of a named API: configured name, then the URL")
    void startupLabelNamed() {
        final var proxy = new ServiceProxy(new ServiceProxyKey("*", "*", "/shop/v2/", 2000), "backend", 80);
        proxy.setName("Fruitshop API");

        assertEquals("Fruitshop API  http://127.0.0.1:2000/shop/v2/", proxy.getStartupLabel());
    }

    @Test
    @DisplayName("Unbracketed IPv6 ip: is bracketed so the URL authority stays valid")
    void explicitIPv6IsBracketed() {
        final var key = new ServiceProxyKey(2000);
        key.setIp("::1");
        final var proxy = new ServiceProxy(key, "backend", 80);

        assertEquals("http://[::1]:2000", proxy.buildUrl());
    }

    @ParameterizedTest(name = "{0} rejects {1}")
    @CsvSource(delimiter = '|', textBlock = """
            internal      | port | port: 2000
            internal      | ip   | ip: 127.0.0.1
            internal      | host | host: example.com
            internal      | path | 'path:\\n    uri: /orders'
            internal      | ssl  | 'ssl:\\n    protocols: TLSv1.3'
            kafkaConsumer | port | port: 2000
            kafkaConsumer | ip   | ip: 127.0.0.1
            kafkaConsumer | host | host: example.com
            kafkaConsumer | path | 'path:\\n    uri: /orders'
            kafkaConsumer | ssl  | 'ssl:\\n    protocols: TLSv1.3'
            jmsConsumer   | port | port: 2000
            jmsConsumer   | ip   | ip: 127.0.0.1
            jmsConsumer   | host | host: example.com
            jmsConsumer   | path | 'path:\\n    uri: /orders'
            jmsConsumer   | ssl  | 'ssl:\\n    protocols: TLSv1.3'
            """)
    @DisplayName("An API without a port does not accept the settings of a port, and the error has the location")
    void apiWithoutPortRejectsPortSettings(String element, String attribute, String setting, @TempDir Path dir) throws Exception {
        final var config = Files.writeString(dir.resolve("apis.yaml"), """
                %s:
                  name: orders
                %s  %s
                """.formatted(element, requiredSettings(element), setting.replace("\\n", "\n")));

        final var defaultRouter = new DefaultRouter();
        try {
            final var e = assertThrows(ConfigurationParsingException.class,
                    () -> loadIntoRouter(defaultRouter, config.toString()));
            assertEquals("Invalid field '%s' in %s".formatted(attribute, element), e.getMessage());
            assertNotNull(e.getParsingContext());
        } finally {
            defaultRouter.shutdownRuntimeComponents();
        }
    }

    private static String requiredSettings(String element) {
        if (!element.equals("kafkaConsumer"))
            return "";
        return """
                  bootstrapServers: localhost:9092
                  topic: orders
                  groupId: membrane
                """;
    }
}
