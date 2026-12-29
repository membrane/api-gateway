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
package com.predic8.membrane.core.interceptor.xslt;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.util.BrokenOffChunkedBody;
import com.predic8.membrane.core.util.EmptyGzipBody;
import com.predic8.membrane.core.util.InvalidContentType;
import com.predic8.membrane.core.util.UndecodableBody;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.xml.sax.InputSource;

import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static org.junit.jupiter.api.Assertions.*;

public class XSLTInterceptorTest {

    Exchange exc = new Exchange(null);
    final XPath xpath = XPathFactory.newInstance().newXPath();

    @Test
    void testRequest() throws Exception {
        exc = new Exchange(null);
        exc.setResponse(ok().body(getClass().getResourceAsStream("/customer.xml"), true).build());

        XSLTInterceptor i = new XSLTInterceptor();
        i.setXslt("classpath:/customer2person.xsl");
        i.init(new DummyTestRouter());
        i.handleResponse(exc);

        //printBodyContent();
        assertXPath("/person/name/first", "Rick");
        assertXPath("/person/name/last", "Cort\u00e9s Ribotta");
        assertXPath("/person/address/street",
                "Calle P\u00fablica \"B\" 5240 Casa 121");
        assertXPath("/person/address/city", "Omaha");
    }

    @Test
    void testXSLTParameter() throws Exception {
        exc = new Exchange(null);
        exc.setResponse(ok().body(getClass().getResourceAsStream("/customer.xml"), true).build());

        exc.setProperty("XSLT_COMPANY", "predic8");

        XSLTInterceptor i = new XSLTInterceptor();
        i.setXslt("classpath:/customer2personAddCompany.xsl");
        i.init(new DummyTestRouter());
        i.handleResponse(exc);

        //printBodyContent();
        assertXPath("/person/name/first", "Rick");
        assertXPath("/person/name/last", "Cort\u00e9s Ribotta");
        assertXPath("/person/address/street",
                "Calle P\u00fablica \"B\" 5240 Casa 121");
        assertXPath("/person/address/city", "Omaha");
        assertXPath("/person/company", "predic8");
    }

    @Test
    void noContentInProlog() throws Exception {
        exc = get("http://localhost/").body("rubbish<?xml verion='1.0'?>").buildExchange();

        var i = new XSLTInterceptor();
        i.setXslt("classpath:/customer2personAddCompany.xsl");
        i.init(new DummyTestRouter());
        assertEquals(ABORT, i.handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        var body = exc.getResponse().getBodyAsStringDecoded();
        assertTrue(body.contains("rubbish"));
        assertTrue(body.contains("not allowed in prolog"));
    }

    @Test
    void mismatchedClosingTag() throws Exception {
        exc = get("http://localhost/").body("<customer><name>Rick</name1></customer>").buildExchange();

        var i = new XSLTInterceptor();
        i.setXslt("classpath:/customer2person.xsl");
        i.init(new DummyTestRouter());
        assertEquals(ABORT, i.handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        var body = exc.getResponse().getBodyAsStringDecoded();
        assertTrue(body.contains("XML parsing failed"));
        assertTrue(body.contains("delimiter"));
    }

    @Test
    void stylesheetErrorIsNotMislabeledAsParsingError() throws Exception {
        exc = get("http://localhost/").body("<customer/>").buildExchange();

        var i = new XSLTInterceptor();
        i.setXslt("classpath:/terminate.xsl");
        i.init(new DummyTestRouter());
        assertEquals(ABORT, i.handleRequest(exc));
        var body = exc.getResponse().getBodyAsStringDecoded();
        assertTrue(body.contains("Error transforming message!"));
        assertFalse(body.contains("XML parsing failed"));
    }

    /**
     * GHSA-23v5-9h8v-7282: the request body must not be parsed with external entity
     * resolution enabled, or a client can make the gateway read local files.
     */
    @Test
    void externalEntityInRequestIsNotResolved(@TempDir Path dir) throws Exception {
        final var secret = dir.resolve("secret.txt");
        Files.writeString(secret, "TOP-SECRET-1234");

        exc = post("http://localhost/").body("""
                <?xml version="1.0"?>
                <!DOCTYPE CUSTOMER [<!ENTITY xxe SYSTEM "%s">]>
                <CUSTOMER><FIRSTNAME>&xxe;</FIRSTNAME><LASTNAME>x</LASTNAME></CUSTOMER>
                """.formatted(secret.toUri())).buildExchange();

        final var i = new XSLTInterceptor();
        i.setXslt("classpath:/customer2person.xsl");
        i.init(new DummyTestRouter());
        assertEquals(ABORT, i.handleRequest(exc));

        assertEquals(400, exc.getResponse().getStatusCode());
        assertFalse(exc.getRequest().getBodyAsStringDecoded().contains("TOP-SECRET-1234"));
        assertFalse(exc.getResponse().getBodyAsStringDecoded().contains("TOP-SECRET-1234"));
    }

    @ParameterizedTest
    @EnumSource
    void requestWithInvalidContentTypeIsRejected(InvalidContentType contentType) throws Exception {
        contentType.assertRequestIsRejected(customer2person(), "<CUSTOMER/>");
    }

    @ParameterizedTest
    @EnumSource
    void responseWithInvalidContentTypeIsRejected(InvalidContentType contentType) throws Exception {
        contentType.assertResponseIsRejected(customer2person(), "<CUSTOMER/>");
    }

    @ParameterizedTest
    @EnumSource
    void requestWithUndecodableBodyIsRejected(UndecodableBody undecodable) throws Exception {
        undecodable.assertRequestIsRejected(customer2person(), "<CUSTOMER/>");
    }

    @ParameterizedTest
    @EnumSource
    void responseWithUndecodableBodyIsRejected(UndecodableBody undecodable) throws Exception {
        undecodable.assertResponseIsRejected(customer2person(), "<CUSTOMER/>");
    }

    @ParameterizedTest
    @EnumSource
    void emptyGzipRequestIsPassedOn(EmptyGzipBody empty) throws Exception {
        empty.assertRequestIsPassedOn(customer2person());
    }

    @ParameterizedTest
    @EnumSource
    void emptyGzipResponseIsPassedOn(EmptyGzipBody empty) throws Exception {
        empty.assertResponseIsPassedOn(customer2person());
    }

    @ParameterizedTest
    @EnumSource
    void requestWithBrokenOffChunkedBodyIsRejected(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertRequestIsRejected(customer2person(), "<CUSTOMER/>");
    }

    @ParameterizedTest
    @EnumSource
    void responseWithBrokenOffChunkedBodyIsRejected(BrokenOffChunkedBody brokenOff) throws Exception {
        brokenOff.assertResponseIsRejected(customer2person(), "<CUSTOMER/>");
    }

    private static XSLTInterceptor customer2person() {
        final var interceptor = new XSLTInterceptor();
        interceptor.setXslt("classpath:/customer2person.xsl");
        interceptor.init(new DummyTestRouter());
        return interceptor;
    }

    private void assertXPath(String xpathExpr, String expected)
            throws XPathExpressionException {
        assertEquals(expected, xpath.evaluate(xpathExpr, new InputSource(exc
                .getResponse().getBodyAsStream())));
    }
}
