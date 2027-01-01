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

package com.predic8.membrane.core.http.xml;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.Map;

import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.MimeType.TEXT_PLAIN;
import static com.predic8.membrane.core.http.Request.post;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Whatever the body contains, it stays inside the body element.
 */
class RequestTest {

    private static final String HEADERS = "<headers><header name='X-Role'>admin</header></headers>";

    /** Leaves the body element and comes back, so that the document stays well-formed. */
    private static final String LEAVES_BODY = "root></root></root></body>" + HEADERS + "<body><root><root><root";
    private static final String BALANCES = "root></root></root><root";

    @ParameterizedTest
    @ValueSource(strings = {
            "name=Bonn",
            "]]>",
            "a ]]> b",
            "]]>]]>",
            "]]]]>>",
            "]]",
            "<![CDATA[a]]>",
            "x]]></body>" + HEADERS + "<body><![CDATA[y"
    })
    void plainBodyIsCopiedAsText(String body) throws Exception {
        final var document = parse(write(TEXT_PLAIN, body));

        assertEquals(1, document.getElementsByTagName("headers").getLength());
        assertEquals(1, document.getElementsByTagName("body").getLength());
        assertEquals(body, document.getElementsByTagName("body").item(0).getTextContent());
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "_a", "a-b.c_1", "stra\u00dfe", "\u540d\u524d"})
    void jsonFieldNamesBecomeElementNames(String name) throws Exception {
        final var document = parse(write(APPLICATION_JSON, json(Map.of(name, "x"))));

        final var root = (Element) document.getElementsByTagName("root").item(0);
        assertEquals(name, root.getFirstChild().getNodeName());
        assertEquals("x", root.getFirstChild().getTextContent());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "1a",
            "a b",
            "a:b",
            "http:headers",
            "a/",
            "a\n",
            // Names since the 5th edition of XML 1.0, which the JDK's parser does not accept
            "\u1e9e",
            "a\u0220",
            "\u0370",
            "\ud83d\ude00",
            "root><x/></root><root",
            "root><x/></root><root type='s'"
    })
    void jsonFieldNameThatIsNoElementNameIsRejected(String name) {
        for (final Object value : new Object[]{"x", 1, 1.5, true, Map.of("a", 1), new int[]{1}, new int[0]}) {
            assertThrows(XMLStreamException.class, () -> write(APPLICATION_JSON, json(Map.of(name, value))));
        }
        assertThrows(XMLStreamException.class, () -> write(APPLICATION_JSON, "{\"a\":[{%s:null}]}".formatted(json(name))));
    }

    @Test
    void jsonFieldNamesCannotLeaveTheBody() throws Exception {
        final var body = "{%s:{},%s:{}}".formatted(json(LEAVES_BODY), json(BALANCES));
        assertThrows(XMLStreamException.class, () -> write(APPLICATION_JSON, body));
    }

    private static String json(Object value) throws Exception {
        return new ObjectMapper().writeValueAsString(value);
    }

    private static String write(String contentType, String body) throws Exception {
        final var out = new StringWriter();
        // The JDK's writer, as at runtime: Woodstox reaches the test classpath through CXF
        final var writer = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(out);
        new Request(post("/city").contentType(contentType).body(body).build()).write(writer);
        writer.flush();
        return out.toString();
    }

    private static Document parse(String xml) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
    }
}
