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

package com.predic8.membrane.core.interceptor.schemavalidation;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.router.DefaultRouter;
import com.predic8.membrane.core.router.TestRouter;
import com.predic8.membrane.core.util.ConfigurationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import javax.xml.transform.TransformerFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.predic8.membrane.core.http.Header.VALIDATION_ERROR_SOURCE;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadIntoRouter;
import static org.junit.jupiter.api.Assertions.*;

class SchematronValidatorTest {

    private static final String SCHEMATRON = "src/test/resources/validation/order.sch";

    private static final String ORDER_WITHOUT_ITEM = """
            <order />
            """;

    private static final String ORDER_WITH_ITEM = """
            <order><item /></order>
            """;

    @Test
    void valid() throws Exception {
        Exchange exc = post("/foo").body(ORDER_WITH_ITEM).buildExchange();
        assertEquals(CONTINUE, createValidator(ErrorDetailsPolicy.FULL).validateMessage(exc, REQUEST));
    }

    /**
     * A non-null {@link ValidatorInterceptor.FailureHandler} used to suppress the report, which
     * made {@code <validator schematron="...">} always answer with an empty {@code <error/>}:
     * {@code createFailureHandler()} never returns null, not even for {@code failureHandler="response"}.
     */
    @Test
    void failureHandlerDoesNotSuppressTheReport() throws Exception {
        Exchange exc = post("/foo").body(ORDER_WITHOUT_ITEM).buildExchange();
        var validator = createValidator(ErrorDetailsPolicy.FULL);

        assertEquals(ABORT, validator.validateMessage(exc, REQUEST));

        String body = exc.getResponse().getBodyAsStringDecoded();
        assertEquals(400, exc.getResponse().getStatusCode());
        assertEquals(REQUEST.name().toLowerCase(), exc.getResponse().getHeader().getFirstValue(VALIDATION_ERROR_SOURCE));
        assertTrue(body.contains("failed-assert"), body);
        assertTrue(body.contains("An order must contain at least one item."), body);
        assertEquals(1, validator.getInvalid());
    }

    @Test
    void validationDetailsOffOmitsTheReport() throws Exception {
        Exchange exc = post("/foo").body(ORDER_WITHOUT_ITEM).buildExchange();

        assertEquals(ABORT, createValidator(new ErrorDetailsPolicy(false, false)).validateMessage(exc, REQUEST));

        String body = exc.getResponse().getBodyAsStringDecoded();
        assertEquals(400, exc.getResponse().getStatusCode());
        assertFalse(body.contains("failed-assert"), body);
        assertFalse(body.contains("An order must contain at least one item."), body);
        assertTrue(body.contains("<error></error>"), body);
    }

    @Test
    void productionModeKeepsTheReport() throws Exception {
        Exchange exc = post("/foo").body(ORDER_WITHOUT_ITEM).buildExchange();

        assertEquals(ABORT, createValidator(new ErrorDetailsPolicy(true, true)).validateMessage(exc, REQUEST));

        assertTrue(exc.getResponse().getBodyAsStringDecoded().contains("An order must contain at least one item."),
                "the schematron is public, so its errors stay visible in production");
    }

    /**
     * GHSA-23v5-9h8v-7282: the message must not be parsed with external entity resolution enabled.
     * The order only becomes valid if the gateway reads the file and inlines its {@code <item/>}.
     */
    @Test
    void externalEntityIsNotResolved(@TempDir Path dir) throws Exception {
        final var file = dir.resolve("item.xml");
        Files.writeString(file, "<item/>");
        final var exc = post("/foo").body("""
                <?xml version="1.0"?>
                <!DOCTYPE order [<!ENTITY xxe SYSTEM "%s">]>
                <order>&xxe;</order>
                """.formatted(file.toUri())).buildExchange();

        assertEquals(ABORT, createValidator(ErrorDetailsPolicy.FULL).validateMessage(exc, REQUEST));
        assertEquals(400, exc.getResponse().getStatusCode());
    }

    /**
     * There is no Spring application context with a YAML configuration.
     */
    @Test
    void yamlConfiguration(@TempDir Path dir) throws Exception {
        Files.copy(Path.of(SCHEMATRON), dir.resolve("order.sch"));
        final var config = Files.writeString(dir.resolve("apis.yaml"), """
                api:
                  port: 2000
                  flow:
                    - validator:
                        schematron: order.sch
                """);

        final var router = new DefaultRouter();
        try {
            loadIntoRouter(router, config.toString());
            final var interceptor = assertInstanceOf(ValidatorInterceptor.class,
                    router.getRuleManager().getRules().getFirst().getFlow().getFirst());
            interceptor.init(router);

            assertEquals(CONTINUE, interceptor.handleRequest(post("/foo").body(ORDER_WITH_ITEM).buildExchange()));

            final var invalid = post("/foo").body(ORDER_WITHOUT_ITEM).buildExchange();
            assertEquals(ABORT, interceptor.handleRequest(invalid));
            assertEquals(400, invalid.getResponse().getStatusCode());
        } finally {
            router.stop();
        }
    }

    @Test
    void applicationContextWithoutTransformerFactory() throws Exception {
        final var validator = createValidator(ErrorDetailsPolicy.FULL, new DefaultListableBeanFactory());
        assertEquals(CONTINUE, validator.validateMessage(post("/foo").body(ORDER_WITH_ITEM).buildExchange(), REQUEST));
        assertEquals(ABORT, validator.validateMessage(post("/foo").body(ORDER_WITHOUT_ITEM).buildExchange(), REQUEST));
    }

    /**
     * ISO Schematron is a different version with its own namespace.
     */
    @Test
    void unsupportedNamespaceIsReported(@TempDir Path dir) throws Exception {
        final var schematron = copyWithNamespace(dir, "xmlns=\"http://purl.oclc.org/dsdl/schematron\"");

        final var e = assertThrows(ConfigurationException.class, () -> createValidator(schematron, ErrorDetailsPolicy.FULL, null));

        assertTrue(e.getMessage().contains(schematron), e.getMessage());
        assertTrue(e.getMessage().contains("http://purl.oclc.org/dsdl/schematron"), e.getMessage());
        assertTrue(e.getMessage().contains("http://www.ascc.net/xml/schematron"), e.getMessage());
    }

    @Test
    void schemaWithoutNamespaceIsAccepted(@TempDir Path dir) throws Exception {
        final var validator = createValidator(copyWithNamespace(dir, ""), ErrorDetailsPolicy.FULL, null);
        assertEquals(CONTINUE, validator.validateMessage(post("/foo").body(ORDER_WITH_ITEM).buildExchange(), REQUEST));
        assertEquals(ABORT, validator.validateMessage(post("/foo").body(ORDER_WITHOUT_ITEM).buildExchange(), REQUEST));
    }

    private static String copyWithNamespace(Path dir, String namespaceDeclaration) throws IOException {
        return Files.writeString(dir.resolve("order.sch"), Files.readString(Path.of(SCHEMATRON))
                .replace("xmlns=\"http://www.ascc.net/xml/schematron\"", namespaceDeclaration)).toString();
    }

    private static SchematronValidator createValidator(ErrorDetailsPolicy policy) throws Exception {
        return createValidator(policy, transformerFactoryBean());
    }

    private static SchematronValidator createValidator(ErrorDetailsPolicy policy, BeanFactory beanFactory) throws Exception {
        return createValidator(SCHEMATRON, policy, beanFactory);
    }

    private static SchematronValidator createValidator(String schematron, ErrorDetailsPolicy policy, BeanFactory beanFactory) throws Exception {
        return new SchematronValidator(schematron, ValidatorInterceptor.FailureHandler.VOID,
                new TestRouter().getResolverMap(), beanFactory, policy);
    }

    private static BeanFactory transformerFactoryBean() {
        var beanFactory = new DefaultListableBeanFactory();
        beanFactory.registerSingleton("transformerFactory", TransformerFactory.newInstance());
        return beanFactory;
    }
}
