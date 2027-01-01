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
package com.predic8.membrane.core.interceptor.soap2json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.AbstractBody;
import com.predic8.membrane.core.http.Body;
import com.predic8.membrane.core.http.ChunkedBody;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.util.BrokenOffChunkedBody;
import com.predic8.membrane.core.util.EmptyGzipBody;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.ByteArrayInputStream;

import static com.predic8.membrane.core.http.Header.CONTENT_ENCODING;
import static com.predic8.membrane.core.http.Header.CONTENT_LENGTH;
import static com.predic8.membrane.core.http.Header.CONTENT_TYPE;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.MimeType.TEXT_EVENT_STREAM;
import static com.predic8.membrane.core.http.MimeType.TEXT_XML_UTF8;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class Soap2JsonInterceptorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String GET_ARTICLE_REQUEST = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <getArticle xmlns="https://example.com/shop"><id xmlns="">42</id></getArticle>
              </s:Body>
            </s:Envelope>""";

    private static final String GET_ARTICLE_RESPONSE = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <ns:getArticleResponse xmlns:ns="https://example.com/shop">
                  <name>Coffee</name>
                  <price>4.5</price>
                  <available>true</available>
                  <tag>organic</tag>
                </ns:getArticleResponse>
              </s:Body>
            </s:Envelope>""";

    private static final String PLACE_ORDER_RESPONSE_SOAP12 = """
            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope">
              <s:Body>
                <ns:placeOrderResponse xmlns:ns="https://example.com/shop"><orderId>7</orderId></ns:placeOrderResponse>
              </s:Body>
            </s:Envelope>""";

    private static final String OUT_OF_STOCK_FAULT = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <s:Fault>
                  <faultcode>s:Server</faultcode>
                  <faultstring>Out of stock at internal-host-7</faultstring>
                  <detail>
                    <ns:outOfStock xmlns:ns="https://example.com/shop"><available>3</available></ns:outOfStock>
                  </detail>
                </s:Fault>
              </s:Body>
            </s:Envelope>""";

    private static final String UNDECLARED = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body><ns:deleteEverything xmlns:ns="https://example.com/shop"/></s:Body>
            </s:Envelope>""";

    private Soap2JsonInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new Soap2JsonInterceptor();
        interceptor.setWsdl("classpath:/ws/two-operations-with-faults.wsdl");
        interceptor.init(new DummyTestRouter());
    }

    private static Exchange requestExchange(String soap) throws Exception {
        final var exc = new Exchange(null);
        exc.setRequest(new Request.Builder().post("/shop").contentType(TEXT_XML_UTF8).body(soap).build());
        return exc;
    }

    private static Exchange responseExchange(String contentType, String soap) {
        final var exc = new Exchange(null);
        exc.setResponse(Response.ok().contentType(contentType).body(soap).build());
        return exc;
    }

    private static JsonNode json(com.predic8.membrane.core.http.Message msg) throws Exception {
        return MAPPER.readTree(msg.getBodyAsStringDecoded());
    }

    @Test
    void aRequestIsConvertedWithTheSchemaOfItsMessage() throws Exception {
        final var exc = requestExchange(GET_ARTICLE_REQUEST);

        assertEquals(CONTINUE, interceptor.handleRequest(exc));
        assertEquals(APPLICATION_JSON, exc.getRequest().getHeader().getContentType());
        assertEquals(42, json(exc.getRequest()).get("id").asInt());
        assertTrue(json(exc.getRequest()).get("id").isNumber(), "xsd:int must become a JSON number");
    }

    @Test
    void aRequestRecordsItsOperationForJson2Soap() throws Exception {
        final var exc = requestExchange(GET_ARTICLE_REQUEST);

        interceptor.handleRequest(exc);
        assertEquals("getArticle", exc.getProperty(Soap2JsonInterceptor.OPERATION_PROPERTY));
    }

    @Test
    void aResponseOrAFaultRecordsNoOperation() throws Exception {
        final var response = responseExchange(TEXT_XML_UTF8, GET_ARTICLE_RESPONSE);
        interceptor.handleResponse(response);
        assertNull(response.getProperty(Soap2JsonInterceptor.OPERATION_PROPERTY));

        final var fault = requestExchange(OUT_OF_STOCK_FAULT);
        interceptor.handleRequest(fault);
        assertNull(fault.getProperty(Soap2JsonInterceptor.OPERATION_PROPERTY));
    }

    @Test
    void aResponseIsConvertedWithTypedValuesAndArrays() throws Exception {
        final var exc = responseExchange(TEXT_XML_UTF8, GET_ARTICLE_RESPONSE);

        assertEquals(CONTINUE, interceptor.handleResponse(exc));
        final var json = json(exc.getResponse());
        assertEquals("Coffee", json.get("name").asText());
        assertTrue(json.get("price").isNumber());
        assertTrue(json.get("available").isBoolean());
        assertTrue(json.get("tag").isArray(), "maxOccurs=unbounded must stay an array with a single item: " + json);
        assertEquals(200, exc.getResponse().getStatusCode());
    }

    @Test
    void aSoap12ResponseIsConverted() throws Exception {
        final var exc = responseExchange("application/soap+xml; charset=utf-8", PLACE_ORDER_RESPONSE_SOAP12);

        assertEquals(CONTINUE, interceptor.handleResponse(exc));
        assertEquals(7, json(exc.getResponse()).get("orderId").asLong());
    }

    @Test
    void aFaultFromTheServiceBecomesA500WithTypedDetailsAndNoFaultString() throws Exception {
        final var exc = responseExchange(TEXT_XML_UTF8, OUT_OF_STOCK_FAULT);
        interceptor.getRouter().getConfiguration().setProduction(true);

        assertEquals(ABORT, interceptor.handleResponse(exc));
        assertEquals(500, exc.getResponse().getStatusCode());
        final var body = exc.getResponse().getBodyAsStringDecoded();
        assertEquals(3, MAPPER.readTree(body).get("details").get("outOfStock").get("available").asInt());
        assertFalse(body.contains("internal-host-7"), "the fault string must not reach the client: " + body);
    }

    @Test
    void undeclaredFaultDetailStaysOutOfAProductionResponse() throws Exception {
        final var exc = responseExchange(TEXT_XML_UTF8, OUT_OF_STOCK_FAULT.replace("</detail>",
                "<trace>at com.example.Stock(db-host-3)</trace></detail>"));
        interceptor.getRouter().getConfiguration().setProduction(true);

        assertEquals(ABORT, interceptor.handleResponse(exc));
        final var body = exc.getResponse().getBodyAsStringDecoded();
        assertEquals(3, MAPPER.readTree(body).get("details").get("outOfStock").get("available").asInt(), body);
        assertFalse(body.contains("db-host-3"), "undeclared fault detail must not reach the client: " + body);
    }

    @Test
    void aResponseElementInTheRequestFlowIsRejected() throws Exception {
        final var exc = requestExchange(GET_ARTICLE_RESPONSE);

        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @Test
    void aRequestElementInTheResponseFlowIsRejected() {
        final var exc = responseExchange(TEXT_XML_UTF8, GET_ARTICLE_REQUEST);

        assertEquals(ABORT, interceptor.handleResponse(exc));
        assertEquals(500, exc.getResponse().getStatusCode());
    }

    @Test
    void aFaultSharingItsLocalNameWithAnotherIsTypedWithItsOwnSchema() throws Exception {
        final var soap2Json = new Soap2JsonInterceptor();
        soap2Json.setWsdl("classpath:/ws/fault-name-collision.wsdl");
        soap2Json.init(new DummyTestRouter());
        final var exc = responseExchange(TEXT_XML_UTF8, """
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
                  <s:Body>
                    <s:Fault>
                      <faultcode>s:Server</faultcode>
                      <faultstring>Insufficient funds</faultstring>
                      <detail><b:Error xmlns:b="https://example.com/billing"><balance>2.5</balance></b:Error></detail>
                    </s:Fault>
                  </s:Body>
                </s:Envelope>""");

        assertEquals(ABORT, soap2Json.handleResponse(exc));
        final var details = json(exc.getResponse()).get("details");
        assertTrue(details.get("{https://example.com/billing}Error").get("balance").isNumber(), details.toString());
    }

    @Test
    void aFaultInTheRequestFlowIsAClientError() throws Exception {
        final var exc = requestExchange(OUT_OF_STOCK_FAULT);

        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @Test
    void anUndeclaredRequestElementIsRejectedWith400NamingIt() throws Exception {
        final var exc = requestExchange(UNDECLARED);
        interceptor.getRouter().getConfiguration().setProduction(true);

        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(exc.getResponse().getBodyAsStringDecoded().contains("deleteEverything"));
    }

    @Test
    void anUndeclaredResponseElementIsA500ThatDoesNotEchoTheBackend() throws Exception {
        final var exc = responseExchange(TEXT_XML_UTF8, UNDECLARED);
        interceptor.getRouter().getConfiguration().setProduction(true);

        assertEquals(ABORT, interceptor.handleResponse(exc));
        assertEquals(500, exc.getResponse().getStatusCode());
        assertFalse(exc.getResponse().getBodyAsStringDecoded().contains("deleteEverything"));
    }

    @Test
    void malformedXmlInTheResponseIsA500() throws Exception {
        final var exc = responseExchange(TEXT_XML_UTF8, "<s:Envelope");

        assertEquals(ABORT, interceptor.handleResponse(exc));
        assertEquals(500, exc.getResponse().getStatusCode());
    }

    @Test
    void aRequestThatIsNotXmlIsRejectedWith415() throws Exception {
        final var exc = new Exchange(null);
        exc.setRequest(new Request.Builder().post("/shop").contentType(APPLICATION_JSON).body("{\"id\":42}").build());

        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertEquals(415, exc.getResponse().getStatusCode());
    }

    @Test
    void aResponseThatIsNotXmlIsA500ThatDoesNotEchoTheBackend() throws Exception {
        final var exc = responseExchange("text/x-internal-format", "secret");
        interceptor.getRouter().getConfiguration().setProduction(true);

        assertEquals(ABORT, interceptor.handleResponse(exc));
        assertEquals(500, exc.getResponse().getStatusCode());
        assertFalse(exc.getResponse().getBodyAsStringDecoded().contains("x-internal-format"));
    }

    @Test
    void anMtomPackageIsNotConverted() throws Exception {
        final var exc = responseExchange("multipart/related; type=\"application/xop+xml\"; boundary=b", "--b--");

        assertEquals(ABORT, interceptor.handleResponse(exc));
        assertEquals(500, exc.getResponse().getStatusCode());
    }

    @Test
    void anEmptyBodyPassesThrough() throws Exception {
        final var exc = responseExchange(TEXT_XML_UTF8, "");

        assertEquals(CONTINUE, interceptor.handleResponse(exc));
        assertEquals(TEXT_XML_UTF8, exc.getResponse().getHeader().getContentType());
    }

    @ParameterizedTest
    @EnumSource
    void anEmptyGzipResponseIsPassedOn(EmptyGzipBody empty) throws Exception {
        empty.assertResponseIsPassedOn(interceptor);
    }

    @ParameterizedTest
    @EnumSource
    void anEmptyResponseIsPassedOn(EmptyGzipBody empty) throws Exception {
        final var exc = responseExchange(TEXT_XML_UTF8, "");
        empty.applyTo(exc.getResponse()).getHeader().removeFields(CONTENT_ENCODING);

        assertEquals(CONTINUE, interceptor.handleResponse(exc));
        assertEquals(200, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @EnumSource
    void aResponseWithABrokenOffChunkedBodyIsRejected(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertResponseIsRejected(interceptor, GET_ARTICLE_RESPONSE);
    }

    @ParameterizedTest
    @EnumSource
    void anEmptyResponseWithoutContentTypeIsPassedOn(EmptyGzipBody empty) throws Exception {
        final var exc = responseExchange(TEXT_XML_UTF8, "");
        empty.applyTo(exc.getResponse()).getHeader().removeFields(CONTENT_TYPE);

        assertEquals(CONTINUE, interceptor.handleResponse(exc));
        assertEquals(200, exc.getResponse().getStatusCode());
    }

    /** It may be an event stream that never ends. */
    @Test
    void aResponseThatIsNotXmlAndEndsWithTheConnectionIsRejectedWithoutReadingIt() throws Exception {
        final var in = new ByteArrayInputStream(new byte[100_000]);

        assertIsRejectedAsNotXml(new Body(in));
        assertEquals(99_999, in.available(), "one byte tells that the body is not empty");
    }

    @Test
    void aChunkedResponseThatIsNotXmlIsRejectedWithoutReadingIt() throws Exception {
        final var in = new ByteArrayInputStream("5\r\nfirst\r\n6\r\nsecond\r\n0\r\n\r\n".getBytes(US_ASCII));

        assertIsRejectedAsNotXml(new ChunkedBody(in));
        assertTrue(in.available() > 0);
    }

    /** Draining the body keeps the connection to the backend usable. */
    @Test
    void aResponseOfDeclaredLengthThatIsNotXmlIsDrainedWithoutKeepingIt() throws Exception {
        final var in = new ByteArrayInputStream(new byte[100_000]);
        final var body = new Body(in, 100_000);

        assertIsRejectedAsNotXml(body);
        assertEquals(0, in.available());
        assertTrue(body.isRead());
        assertEquals(0, body.getLength());
    }

    private void assertIsRejectedAsNotXml(AbstractBody body) throws Exception {
        final var exc = responseExchange(TEXT_EVENT_STREAM, "");
        exc.getResponse().setBody(body);
        exc.getResponse().getHeader().removeFields(CONTENT_LENGTH);

        assertEquals(ABORT, interceptor.handleResponse(exc));
        assertEquals(500, exc.getResponse().getStatusCode());
        final var problem = exc.getResponse().getBodyAsStringDecoded();
        assertTrue(problem.contains("is not a SOAP message"), problem);
    }
}
