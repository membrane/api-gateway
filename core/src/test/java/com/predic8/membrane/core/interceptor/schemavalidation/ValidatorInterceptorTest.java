/* Copyright 2011, 2012 predic8 GmbH, www.predic8.com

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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.schemavalidation.json.SchemaMappings;
import com.predic8.membrane.core.resolver.ResolverMap;
import com.predic8.membrane.core.resolver.ResourceRetrievalException;
import com.predic8.membrane.core.router.*;
import com.predic8.membrane.core.util.BrokenOffChunkedBody;
import com.predic8.membrane.core.util.ConfigurationException;
import com.predic8.membrane.core.util.EmptyGzipBody;
import com.predic8.membrane.core.util.InvalidContentType;
import com.predic8.membrane.core.util.UndecodableBody;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadIntoRouter;
import static com.predic8.membrane.test.TestUtil.getPathFromResource;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


public class ValidatorInterceptorTest {

    private static Request requestTB;

    private static Request requestXService;

    private static Exchange exc;

    private static Router router;

    public static final String ARTICLE_SERVICE_WSDL = "classpath:/validation/ArticleService.wsdl";

    public static final String ARTICLE_SERVICE_BOM_WSDL = "classpath:/validation/ArticleService-bom.xml";

    public static final String BLZ_SERVICE_WSDL = "classpath:/validation/BLZService.xml";

    public static final String E_MAIL_SERVICE_WSDL = "classpath:/validation/XWebEmailValidation.wsdl.xml";


    @BeforeAll
    public static void setUp() throws URISyntaxException {
        requestTB = post("http://thomas-bayer.com").build();
        requestXService = post("http://ws.xwebservices.com").build();
        exc = new Exchange(null);
        router = new DummyTestRouter();
    }

    @Test
    void testHandleRequestValidBLZMessage() throws Exception {
        assertEquals(CONTINUE, getOutcome(requestTB, createValidatorInterceptor(BLZ_SERVICE_WSDL), getPathFromResource("/getBank.xml")));
    }

    @Test
    void testHandleRequestInvalidBLZMessage() throws Exception {
        assertEquals(ABORT, getOutcome(requestTB, createValidatorInterceptor(BLZ_SERVICE_WSDL), getPathFromResource("/getBankInvalid.xml")));
    }

    @Test
    void testHandleRequestValidArticleMessage() throws Exception {
        assertEquals(CONTINUE, getOutcome(requestTB, createValidatorInterceptor(ARTICLE_SERVICE_WSDL), getPathFromResource("/validation/articleRequest.xml")));
    }

    @Test
    void testHandleRequestValidArticleMessageBOM() throws Exception {
        assertEquals(CONTINUE, getOutcome(requestTB, createValidatorInterceptor(ARTICLE_SERVICE_BOM_WSDL), getPathFromResource("/validation/articleRequest-bom.xml")));
    }

    @Test
    void testHandleNonSOAPXMLMessage() throws Exception {
        assertEquals(ABORT, getOutcome(requestTB, createValidatorInterceptor(ARTICLE_SERVICE_WSDL), getPathFromResource("/customer.xml")));
    }

    @Test
    void testHandleRequestInvalidArticleMessage() throws Exception {
        assertEquals(ABORT, getOutcome(requestTB, createValidatorInterceptor(ARTICLE_SERVICE_WSDL), getPathFromResource("/validation/articleRequestInvalid.xml")));
    }

    @Test
    void testHandleRequestInvalidArticleMessageBOM() throws Exception {
        assertEquals(ABORT, getOutcome(requestTB, createValidatorInterceptor(ARTICLE_SERVICE_BOM_WSDL), getPathFromResource("/validation/articleRequestInvalid-bom.xml")));
    }

    @Test
    void testHandleResponseValidArticleMessage() throws Exception {
        exc.setRequest(requestTB);
        exc.setResponse(Response.ok().body(getContent(getPathFromResource("/validation/articleResponse.xml"))).build());
        assertEquals(CONTINUE, createValidatorInterceptor(ARTICLE_SERVICE_WSDL).handleResponse(exc));
    }

    @Test
    void testHandleResponseValidArticleMessageGzipped() throws Exception {
        exc.setRequest(requestTB);
        exc.setResponse(Response.ok().body(getContent(getPathFromResource("/validation/articleResponse.xml.gz"))).header("Content-Encoding", "gzip").build());
        assertEquals(CONTINUE, createValidatorInterceptor(ARTICLE_SERVICE_WSDL).handleResponse(exc));
    }

    @Test
    void testHandleResponseValidArticleMessageBrotli() throws Exception {
        exc.setRequest(requestTB);
        exc.setResponse(Response.ok().body(getContent(getPathFromResource("/validation/articleResponse.xml.br"))).header("Content-Encoding", "br").build());
        assertEquals(CONTINUE, createValidatorInterceptor(ARTICLE_SERVICE_WSDL).handleResponse(exc));
    }

    @Test
    void testHandleRequestValidEmailMessage() throws Exception {
        assertEquals(CONTINUE, getOutcome(requestXService, createValidatorInterceptor(E_MAIL_SERVICE_WSDL), getPathFromResource("/validation/validEmail.xml")));
    }

    @Test
    void testHandleRequestInvalidEmailMessageDoubleEMailElement() throws Exception {
        assertEquals(ABORT, getOutcome(requestXService, createValidatorInterceptor(E_MAIL_SERVICE_WSDL), getPathFromResource("/validation/invalidEmail.xml")));
    }

    @Test
    void testHandleRequestInvalidEmailMessageDoubleRequestElement() throws Exception {
        assertEquals(ABORT, getOutcome(requestXService, createValidatorInterceptor(E_MAIL_SERVICE_WSDL), getPathFromResource("/validation/invalidEmail2.xml")));
    }

    @Test
    void testHandleRequestInvalidEmailMessageUnknownElement() throws Exception {
        assertEquals(ABORT, getOutcome(requestXService, createValidatorInterceptor(E_MAIL_SERVICE_WSDL), getPathFromResource("validation/invalidEmail3.xml")));
    }

    @Test
    void testSchemaValidation() throws Exception {
        assertEquals(CONTINUE, getOutcome(requestTB, createSchemaValidatorInterceptor(getPathFromResource("/validation/order.xsd")), getPathFromResource("validation/order.xml")));
        assertEquals(ABORT, getOutcome(requestTB, createSchemaValidatorInterceptor(getPathFromResource("/validation/order.xsd")), getPathFromResource("validation/invalid-order.xml")));
    }

    /**
     * The {@code validationDetails} attribute must reach the validator that actually renders the
     * error response.
     */
    @Test
    void validationDetailsIsPassedToTheValidator() throws Exception {
        JsonNode jn = rejectInvalidOrder(createSchemaValidatorInterceptor(getPathFromResource("/validation/order.xsd"), false));

        assertEquals("XML message validation failed", jn.get("title").asText());
        assertNull(jn.get("validation"));
    }

    @Test
    void validationDetailsDefaultsToOn() throws Exception {
        var interceptor = createSchemaValidatorInterceptor(getPathFromResource("/validation/order.xsd"));
        assertTrue(interceptor.isValidationDetails());

        assertEquals(1, rejectInvalidOrder(interceptor).get("validation").size());
    }

    private JsonNode rejectInvalidOrder(ValidatorInterceptor interceptor) throws Exception {
        Exchange exchange = new Exchange(null);
        exchange.setRequest(post("http://thomas-bayer.com")
                .body(getContent(getPathFromResource("validation/invalid-order.xml"))).build());

        assertEquals(ABORT, interceptor.handleRequest(exchange));

        return new ObjectMapper().readTree(exchange.getResponse().getBodyAsStreamDecoded());
    }

    private Outcome getOutcome(Request request, Interceptor interceptor, String fileName) throws Exception {
        request.setBodyContent(getContent(fileName));
        exc.setRequest(request);
        return interceptor.handleRequest(exc);
    }

    private byte[] getContent(String fileName) throws IOException {
        return Files.readAllBytes(Path.of(fileName));
    }

    /**
     * A relative {@code location} in {@code schemaMappings} is resolved against the directory of the
     * configuration file, like {@code jsonSchema}, and not against the working directory.
     */
    @Test
    void schemaMappingLocationIsResolvedAgainstConfigurationFile(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("animals.schema.json"), """
                {"type": "array", "items": {"$ref": "urn:zoo:animal"}}""");
        Files.writeString(dir.resolve("animal.schema.json"), """
                {"type": "object", "required": ["name"], "properties": {"name": {"type": "string"}}}""");
        final var config = dir.resolve("apis.yaml");
        Files.writeString(config, """
                api:
                  port: 2000
                  flow:
                    - validator:
                        jsonSchema: animals.schema.json
                        schemaMappings:
                          schemas:
                            - id: urn:zoo:animal
                              location: animal.schema.json
                """);

        final var configRouter = new DefaultRouter();
        try {
            loadIntoRouter(configRouter, config.toString());
            final var interceptor = assertInstanceOf(ValidatorInterceptor.class,
                    configRouter.getRuleManager().getRules().getFirst().getFlow().getFirst());
            interceptor.init(configRouter);

            assertEquals(CONTINUE, validateJson(interceptor, """
                    [{"name": "Lion"}]"""));
            assertEquals(ABORT, validateJson(interceptor, """
                    [{"legs": 4}]"""));
        } finally {
            configRouter.stop();
        }
    }

    /**
     * A relative {@code location} in {@code schemaMappings} that come from a component in an included
     * file is resolved against the directory of that file, not against the validator's file.
     */
    @Test
    void sharedSchemaMappingLocationIsResolvedAgainstDeclaringFile(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("animals.schema.json"), """
                {"type": "array", "items": {"$ref": "urn:zoo:animal"}}""");
        final var shared = Files.createDirectory(dir.resolve("shared"));
        Files.writeString(shared.resolve("animal.schema.json"), """
                {"type": "object", "required": ["name"], "properties": {"name": {"type": "string"}}}""");
        Files.writeString(shared.resolve("mappings.yaml"), """
                components:
                  zooMappings:
                    schemaMappings:
                      schemas:
                        - id: urn:zoo:animal
                          location: animal.schema.json
                """);
        final var config = dir.resolve("apis.yaml");
        Files.writeString(config, """
                include:
                  - shared/mappings.yaml
                ---
                api:
                  port: 2000
                  flow:
                    - validator:
                        jsonSchema: animals.schema.json
                        $ref: '#/components/zooMappings'
                """);

        final var configRouter = new DefaultRouter();
        try {
            loadIntoRouter(configRouter, config.toString());
            final var interceptor = assertInstanceOf(ValidatorInterceptor.class,
                    configRouter.getRuleManager().getRules().getFirst().getFlow().getFirst());
            interceptor.init(configRouter);

            assertEquals(CONTINUE, validateJson(interceptor, """
                    [{"name": "Lion"}]"""));
            assertEquals(ABORT, validateJson(interceptor, """
                    [{"legs": 4}]"""));
        } finally {
            configRouter.stop();
        }
    }

    /**
     * A mapped location with a scheme, like {@code catalog:animal} for a custom resolver, is passed to the
     * resolver as it is, not resolved against the configuration file.
     */
    @Test
    void schemaMappingLocationWithSchemeIsKept(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("animals.schema.json"), """
                {"type": "array", "items": {"$ref": "urn:zoo:animal"}}""");
        final var config = dir.resolve("apis.yaml");
        Files.writeString(config, """
                api:
                  port: 2000
                  flow:
                    - validator:
                        jsonSchema: animals.schema.json
                        schemaMappings:
                          schemas:
                            - id: urn:zoo:animal
                              location: catalog:animal
                """);
        final var resolved = new ArrayList<String>();
        final var catalog = new ResolverMap() {
            @Override
            public InputStream resolve(String uri) throws ResourceRetrievalException {
                if (!uri.startsWith("catalog:"))
                    return super.resolve(uri);
                resolved.add(uri);
                return new ByteArrayInputStream("""
                        {"type": "object", "required": ["name"], "properties": {"name": {"type": "string"}}}""".getBytes(UTF_8));
            }
        };

        final var configRouter = new DefaultRouter() {
            @Override
            public ResolverMap getResolverMap() {
                return catalog;
            }
        };
        try {
            loadIntoRouter(configRouter, config.toString());
            final var interceptor = assertInstanceOf(ValidatorInterceptor.class,
                    configRouter.getRuleManager().getRules().getFirst().getFlow().getFirst());
            interceptor.init(configRouter);

            assertEquals(CONTINUE, validateJson(interceptor, """
                    [{"name": "Lion"}]"""));
            assertEquals(ABORT, validateJson(interceptor, """
                    [{"legs": 4}]"""));
            assertEquals(List.of("catalog:animal"), resolved);
        } finally {
            configRouter.stop();
        }
    }

    /**
     * An escaped character in a mapped location is decoded once, when the file is opened.
     */
    @Test
    void schemaMappingLocationKeepsEscapedCharacters(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("animals.schema.json"), """
                {"type": "array", "items": {"$ref": "urn:zoo:animal"}}""");
        Files.writeString(dir.resolve("animal+type.json"), """
                {"type": "object", "required": ["name"], "properties": {"name": {"type": "string"}}}""");
        final var config = dir.resolve("apis.yaml");
        Files.writeString(config, """
                api:
                  port: 2000
                  flow:
                    - validator:
                        jsonSchema: animals.schema.json
                        schemaMappings:
                          schemas:
                            - id: urn:zoo:animal
                              location: animal%2Btype.json
                """);

        final var configRouter = new DefaultRouter();
        try {
            loadIntoRouter(configRouter, config.toString());
            final var interceptor = assertInstanceOf(ValidatorInterceptor.class,
                    configRouter.getRuleManager().getRules().getFirst().getFlow().getFirst());
            interceptor.init(configRouter);

            assertEquals(CONTINUE, validateJson(interceptor, """
                    [{"name": "Lion"}]"""));
            assertEquals(ABORT, validateJson(interceptor, """
                    [{"legs": 4}]"""));
        } finally {
            configRouter.stop();
        }
    }

    /**
     * A single {@code schemaMappings} entry referenced from a component in an included file is
     * resolved against the directory of that file, not against the validator's file.
     */
    @Test
    void referencedSchemaMappingEntryIsResolvedAgainstDeclaringFile(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("animals.schema.json"), """
                {"type": "array", "items": {"$ref": "urn:zoo:animal"}}""");
        final var shared = Files.createDirectory(dir.resolve("shared"));
        Files.writeString(shared.resolve("animal.schema.json"), """
                {"type": "object", "required": ["name"], "properties": {"name": {"type": "string"}}}""");
        Files.writeString(shared.resolve("animal.yaml"), """
                components:
                  animal:
                    schema:
                      id: urn:zoo:animal
                      location: animal.schema.json
                """);
        final var config = dir.resolve("apis.yaml");
        Files.writeString(config, """
                include:
                  - shared/animal.yaml
                ---
                api:
                  port: 2000
                  flow:
                    - validator:
                        jsonSchema: animals.schema.json
                        schemaMappings:
                          schemas:
                            - $ref: '#/components/animal'
                """);

        final var configRouter = new DefaultRouter();
        try {
            loadIntoRouter(configRouter, config.toString());
            final var interceptor = assertInstanceOf(ValidatorInterceptor.class,
                    configRouter.getRuleManager().getRules().getFirst().getFlow().getFirst());
            interceptor.init(configRouter);

            assertEquals(CONTINUE, validateJson(interceptor, """
                    [{"name": "Lion"}]"""));
            assertEquals(ABORT, validateJson(interceptor, """
                    [{"legs": 4}]"""));
        } finally {
            configRouter.stop();
        }
    }

    /**
     * An absolute filesystem path in {@code schemaMappings} stays a local file, even when the
     * configuration was loaded from the classpath.
     */
    @Test
    void absoluteSchemaMappingLocationIsKeptForClasspathConfiguration(@TempDir Path dir) throws Exception {
        final var schema = dir.resolve("animals.schema.json");
        Files.writeString(schema, """
                {"type": "array", "items": {"$ref": "urn:zoo:animal"}}""");
        final var mapped = dir.resolve("animal.schema.json");
        Files.writeString(mapped, """
                {"type": "object", "required": ["name"], "properties": {"name": {"type": "string"}}}""");

        final var classpathRouter = new DefaultRouter();
        classpathRouter.getConfiguration().setBaseLocation("classpath:/validation/apis.yaml");

        final var schemaMapping = new SchemaMappings.Schema();
        schemaMapping.setId("urn:zoo:animal");
        schemaMapping.setLocation(mapped.toAbsolutePath().toString());
        final var schemaMappings = new SchemaMappings();
        schemaMappings.setSchemas(List.of(schemaMapping));

        final var interceptor = new ValidatorInterceptor();
        interceptor.setResourceResolver(new ResolverMap());
        interceptor.setJsonSchema(schema.toUri().toString());
        interceptor.setReferenceSchemas(schemaMappings);
        try {
            interceptor.init(classpathRouter);

            assertEquals(CONTINUE, validateJson(interceptor, """
                    [{"name": "Lion"}]"""));
            assertEquals(ABORT, validateJson(interceptor, """
                    [{"legs": 4}]"""));
        } finally {
            classpathRouter.stop();
        }
    }

    private Outcome validateJson(ValidatorInterceptor interceptor, String json) throws Exception {
        final var exchange = post("/").json(json).buildExchange();
        return interceptor.handleRequest(exchange);
    }

    @Test
    void headersWithoutWsdlIsRejected() {
        var interceptor = new ValidatorInterceptor();
        interceptor.setResourceResolver(new ResolverMap());
        interceptor.setSchema("src/test/resources/validation/order.xsd");
        interceptor.setHeaders(WSDLValidator.HeaderValidation.DECLARED);

        var e = assertThrows(ConfigurationException.class, () -> interceptor.init(router));
        assertTrue(e.getMessage().contains("headers"), e.getMessage());
    }

    @Test
    void requireBoundHeadersWithoutWsdlIsRejected() {
        final var interceptor = new ValidatorInterceptor();
        interceptor.setResourceResolver(new ResolverMap());
        interceptor.setSchema("src/test/resources/validation/order.xsd");
        interceptor.setRequireBoundHeaders(true);

        final var e = assertThrows(ConfigurationException.class, () -> interceptor.init(router));
        assertTrue(e.getMessage().contains("requireBoundHeaders"), e.getMessage());
    }

    @ParameterizedTest
    @EnumSource
    void wsdlRejectsRequestWithInvalidContentType(InvalidContentType contentType) throws Exception {
        contentType.assertRequestIsRejected(createValidatorInterceptor(ARTICLE_SERVICE_WSDL),
                new String(getContent(getPathFromResource("/validation/articleRequest.xml")), UTF_8));
    }

    @ParameterizedTest
    @EnumSource
    void wsdlRejectsResponseWithInvalidContentType(InvalidContentType contentType) throws Exception {
        contentType.assertResponseIsRejected(createValidatorInterceptor(ARTICLE_SERVICE_WSDL),
                new String(getContent(getPathFromResource("/validation/articleResponse.xml")), UTF_8));
    }

    @ParameterizedTest
    @EnumSource
    void schemaRejectsRequestWithInvalidContentType(InvalidContentType contentType) throws Exception {
        contentType.assertRequestIsRejected(createSchemaValidatorInterceptor(getPathFromResource("/validation/order.xsd")),
                new String(getContent(getPathFromResource("/validation/order.xml")), UTF_8));
    }

    @ParameterizedTest
    @EnumSource
    void schemaRejectsResponseWithInvalidContentType(InvalidContentType contentType) throws Exception {
        contentType.assertResponseIsRejected(createSchemaValidatorInterceptor(getPathFromResource("/validation/order.xsd")),
                new String(getContent(getPathFromResource("/validation/order.xml")), UTF_8));
    }

    @ParameterizedTest
    @EnumSource
    void schematronRejectsRequestWithInvalidContentType(InvalidContentType contentType) throws Exception {
        contentType.assertRequestIsRejected(createSchematronValidatorInterceptor(),
                "<order><item/></order>");
    }

    @ParameterizedTest
    @EnumSource
    void schematronRejectsResponseWithInvalidContentType(InvalidContentType contentType) throws Exception {
        contentType.assertResponseIsRejected(createSchematronValidatorInterceptor(),
                "<order><item/></order>");
    }

    @ParameterizedTest
    @EnumSource
    void wsdlRejectsRequestWithUndecodableBody(UndecodableBody undecodable) throws Exception {
        undecodable.assertRequestIsRejected(createValidatorInterceptor(ARTICLE_SERVICE_WSDL),
                new String(getContent(getPathFromResource("/validation/articleRequest.xml")), UTF_8));
    }

    @ParameterizedTest
    @EnumSource
    void wsdlRejectsResponseWithUndecodableBody(UndecodableBody undecodable) throws Exception {
        undecodable.assertResponseIsRejected(createValidatorInterceptor(ARTICLE_SERVICE_WSDL),
                new String(getContent(getPathFromResource("/validation/articleResponse.xml")), UTF_8));
    }

    @ParameterizedTest
    @EnumSource
    void schemaRejectsRequestWithUndecodableBody(UndecodableBody undecodable) throws Exception {
        undecodable.assertRequestIsRejected(createSchemaValidatorInterceptor(getPathFromResource("/validation/order.xsd")),
                new String(getContent(getPathFromResource("/validation/order.xml")), UTF_8));
    }

    @ParameterizedTest
    @EnumSource
    void schemaRejectsResponseWithUndecodableBody(UndecodableBody undecodable) throws Exception {
        undecodable.assertResponseIsRejected(createSchemaValidatorInterceptor(getPathFromResource("/validation/order.xsd")),
                new String(getContent(getPathFromResource("/validation/order.xml")), UTF_8));
    }

    @ParameterizedTest
    @EnumSource
    void schematronRejectsRequestWithUndecodableBody(UndecodableBody undecodable) throws Exception {
        undecodable.assertRequestIsRejected(createSchematronValidatorInterceptor(), "<order><item/></order>");
    }

    @ParameterizedTest
    @EnumSource
    void schematronRejectsResponseWithUndecodableBody(UndecodableBody undecodable) throws Exception {
        undecodable.assertResponseIsRejected(createSchematronValidatorInterceptor(), "<order><item/></order>");
    }

    @ParameterizedTest
    @EnumSource
    void wsdlPassesOnEmptyGzipRequest(EmptyGzipBody empty) throws Exception {
        empty.assertRequestIsPassedOn(createValidatorInterceptor(ARTICLE_SERVICE_WSDL));
    }

    @ParameterizedTest
    @EnumSource
    void wsdlPassesOnEmptyGzipResponse(EmptyGzipBody empty) throws Exception {
        empty.assertResponseIsPassedOn(createValidatorInterceptor(ARTICLE_SERVICE_WSDL));
    }

    @ParameterizedTest
    @EnumSource
    void schemaPassesOnEmptyGzipRequest(EmptyGzipBody empty) throws Exception {
        empty.assertRequestIsPassedOn(createSchemaValidatorInterceptor(getPathFromResource("/validation/order.xsd")));
    }

    @ParameterizedTest
    @EnumSource
    void schemaPassesOnEmptyGzipResponse(EmptyGzipBody empty) throws Exception {
        empty.assertResponseIsPassedOn(createSchemaValidatorInterceptor(getPathFromResource("/validation/order.xsd")));
    }

    @ParameterizedTest
    @EnumSource
    void schematronPassesOnEmptyGzipRequest(EmptyGzipBody empty) throws Exception {
        empty.assertRequestIsPassedOn(createSchematronValidatorInterceptor());
    }

    @ParameterizedTest
    @EnumSource
    void schematronPassesOnEmptyGzipResponse(EmptyGzipBody empty) throws Exception {
        empty.assertResponseIsPassedOn(createSchematronValidatorInterceptor());
    }

    @ParameterizedTest
    @EnumSource
    void wsdlRejectsRequestWithBrokenOffChunkedBody(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertRequestIsRejected(createValidatorInterceptor(ARTICLE_SERVICE_WSDL),
                new String(getContent(getPathFromResource("/validation/articleRequest.xml")), UTF_8));
    }

    @ParameterizedTest
    @EnumSource
    void wsdlRejectsResponseWithBrokenOffChunkedBody(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertResponseIsRejected(createValidatorInterceptor(ARTICLE_SERVICE_WSDL),
                new String(getContent(getPathFromResource("/validation/articleResponse.xml")), UTF_8));
    }

    @ParameterizedTest
    @EnumSource
    void schemaRejectsRequestWithBrokenOffChunkedBody(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertRequestIsRejected(createSchemaValidatorInterceptor(getPathFromResource("/validation/order.xsd")),
                new String(getContent(getPathFromResource("/validation/order.xml")), UTF_8));
    }

    @ParameterizedTest
    @EnumSource
    void schemaRejectsResponseWithBrokenOffChunkedBody(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertResponseIsRejected(createSchemaValidatorInterceptor(getPathFromResource("/validation/order.xsd")),
                new String(getContent(getPathFromResource("/validation/order.xml")), UTF_8));
    }

    @ParameterizedTest
    @EnumSource
    void schematronRejectsRequestWithBrokenOffChunkedBody(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertRequestIsRejected(createSchematronValidatorInterceptor(),
                "<order><item/></order>");
    }

    @ParameterizedTest
    @EnumSource
    void schematronRejectsResponseWithBrokenOffChunkedBody(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertResponseIsRejected(createSchematronValidatorInterceptor(),
                "<order><item/></order>");
    }

    @ParameterizedTest
    @EnumSource
    void jsonSchemaPassesOnEmptyGzipRequest(EmptyGzipBody empty, @TempDir Path dir) throws Exception {
        empty.assertRequestIsPassedOn(createJsonSchemaValidatorInterceptor(dir));
    }

    @ParameterizedTest
    @EnumSource
    void jsonSchemaPassesOnEmptyGzipResponse(EmptyGzipBody empty, @TempDir Path dir) throws Exception {
        empty.assertResponseIsPassedOn(createJsonSchemaValidatorInterceptor(dir));
    }

    @ParameterizedTest
    @EnumSource
    void jsonSchemaRejectsRequestWithBrokenOffChunkedBody(BrokenOffChunkedBody brokenOff, @TempDir Path dir) throws Exception {
        brokenOff.assertRequestIsRejected(createJsonSchemaValidatorInterceptor(dir), """
                {"name": "Lion"}""");
    }

    @ParameterizedTest
    @EnumSource
    void jsonSchemaRejectsResponseWithBrokenOffChunkedBody(BrokenOffChunkedBody brokenOff, @TempDir Path dir) throws Exception {
        brokenOff.assertResponseIsRejected(createJsonSchemaValidatorInterceptor(dir), """
                {"name": "Lion"}""");
    }

    private ValidatorInterceptor createJsonSchemaValidatorInterceptor(Path dir) throws IOException {
        final var schema = dir.resolve("animal.schema.json");
        Files.writeString(schema, """
                {"type": "object", "required": ["name"]}""");
        final var interceptor = new ValidatorInterceptor();
        interceptor.setResourceResolver(new ResolverMap());
        interceptor.setJsonSchema(schema.toUri().toString());
        interceptor.init(router);
        return interceptor;
    }

    private ValidatorInterceptor createSchematronValidatorInterceptor() {
        final var interceptor = new ValidatorInterceptor();
        interceptor.setResourceResolver(new ResolverMap());
        interceptor.setSchematron("classpath:/validation/order.sch");
        interceptor.init(router);
        return interceptor;
    }

    private ValidatorInterceptor createSchemaValidatorInterceptor(String schema) {
        return createSchemaValidatorInterceptor(schema, true);
    }

    private ValidatorInterceptor createSchemaValidatorInterceptor(String schema, boolean validationDetails) {
        ValidatorInterceptor interceptor = new ValidatorInterceptor();
        interceptor.setResourceResolver(new ResolverMap());
        interceptor.setSchema(schema);
        interceptor.setValidationDetails(validationDetails);
        interceptor.init(router);
        return interceptor;
    }

    private ValidatorInterceptor createValidatorInterceptor(String wsdl) {
        ValidatorInterceptor interceptor = new ValidatorInterceptor();
        interceptor.setResourceResolver(new ResolverMap());
        interceptor.setWsdl(wsdl);
        interceptor.init(router);
        return interceptor;
    }

}
