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

import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.util.UndecodableBody;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.util.zip.GZIPOutputStream;

import static com.predic8.membrane.core.http.Header.CONTENT_ENCODING;
import static com.predic8.membrane.core.http.Response.ok;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.*;

class PlainBodyTest {

    private static final String BODY = "name=K\u00f6ln";
    private static final String WRITTEN = "<body type=\"plain\"><![CDATA[%s]]></body>".formatted(BODY);

    @Test
    void copiesTheBody() throws Exception {
        assertEquals(WRITTEN, write(text(BODY.getBytes(ISO_8859_1))));
    }

    @Test
    void decodesTheBody() throws Exception {
        final var response = text(gzip(BODY.getBytes(ISO_8859_1)));
        response.getHeader().setValue(CONTENT_ENCODING, "gzip");

        assertEquals(WRITTEN, write(response));
    }

    /** There is nothing to decode, whether the length is declared or not. */
    @ParameterizedTest
    @CsvSource({
            "gzip,    Content-Length: 0,          ''",
            "gzip,    Transfer-Encoding: chunked, 0",
            "deflate, Content-Length: 0,          ''",
            "deflate, Transfer-Encoding: chunked, 0",
            "br,      Content-Length: 0,          ''",
            "br,      Transfer-Encoding: chunked, 0"
    })
    void emptyBodyWithContentEncodingIsWrittenAsEmptyText(String encoding, String framing, String lastChunk) throws Exception {
        final var body = lastChunk.isEmpty() ? "" : lastChunk + "\r\n\r\n";
        final var response = new Response();
        response.read(new ByteArrayInputStream("HTTP/1.1 200 OK\r\nContent-Encoding: %s\r\n%s\r\n\r\n%s"
                .formatted(encoding, framing, body).getBytes(ISO_8859_1)), true);

        assertEquals("<body type=\"plain\"><![CDATA[]]></body>", write(response));
    }

    /** The failure must not end up as content in the document. */
    @ParameterizedTest
    @EnumSource
    void undecodableBodyIsNotWritten(UndecodableBody undecodable) throws Exception {
        final var response = undecodable.applyTo(ok().build(), BODY);

        assertTrue(assertThrows(ReadingBodyException.class, () -> write(response)).belongsTo(response));
    }

    private static Response text(byte[] body) {
        return ok().contentType("text/plain; charset=iso-8859-1").body(body).build();
    }

    private static byte[] gzip(byte[] content) throws IOException {
        final var compressed = new ByteArrayOutputStream();
        try (final var gzip = new GZIPOutputStream(compressed)) {
            gzip.write(content);
        }
        return compressed.toByteArray();
    }

    private static String write(Message message) throws XMLStreamException {
        final var out = new StringWriter();
        // The JDK's writer, as at runtime: Woodstox reaches the test classpath through CXF
        final var writer = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(out);
        writer.writeStartElement("body");
        new PlainBody(message).write(writer);
        writer.writeEndElement();
        writer.flush();
        return out.toString();
    }
}
