/* Copyright 2023 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.http;

import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.ParameterList;
import jakarta.mail.internet.ParseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

import java.util.List;

import static com.predic8.membrane.core.http.MimeType.*;
import static org.junit.jupiter.api.Assertions.*;

public class MimeTypeTest {

    @ParameterizedTest
    @ValueSource(strings = {"zip", "octet-stream"})
    void isBinarySubtypes(String subtype) {
        assertTrue(isBinary("foo/" + subtype), subtype);
    }

    @ParameterizedTest
    @ValueSource(strings = {"audio", "image", "video"})
    void isBinaryPrimaryTypes(String primary) {
        assertTrue(isBinary(primary + "/foo"), primary);
    }

    @ParameterizedTest
    @ValueSource(strings = {"xml", "xhtml", "svg"})
    void isXML(String subtype) {
        assertTrue(MimeType.isXML("foo/" + subtype), subtype);
    }

    @Test
    void parameters() throws ParseException {
        ContentType ct = new ContentType("text/xml; charset=utf-8");
        ParameterList pl = ct.getParameterList();
    }

    @Test
    void sortMimeTypeByQualityFactorTest() {
        assertEquals(List.of(
                        new MediaType("image", "webp"),
                        new MediaType("application", "json",0.9),
                        new MediaType("application", "xml", 0.8),
                        new MediaType("text", "html", 0.7),
                        new MediaType("*","*",0.6)
                ),
                sortMimeTypeByQualityFactorDescending("text/html;q=0.7, application/json;q=0.9, application/xml;q=0.8, image/webp, */*;q=0.6"));
    }

    @Test
    void sortMimeTypeByQualityFactorDefault() {
        assertEquals(List.of(
                        new MediaType("application", "json"),
                        new MediaType("text", "xml", 0.9),
                        new MediaType("*","*",0.8)
                ),
                sortMimeTypeByQualityFactorDescending("text/xml;q=0.9, application/json, */*;q=0.8"));
    }

    // Equal quality values must keep the order the client listed them in. Sorting ascending and
    // then reversing flips ties, so e.g. Axios' default Accept header yields */* first.
    @Test
    void sortMimeTypeByQualityFactorKeepsClientOrderOnTies() {
        assertEquals(List.of(
                        new MediaType("application", "json"),
                        new MediaType("text", "plain"),
                        new MediaType("*", "*")
                ),
                sortMimeTypeByQualityFactorDescending("application/json, text/plain, */*"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/json-foo", "application/JSON-foo", APPLICATION_PROBLEM_JSON, "foo/foo+json"})
    void isJson(String type) {
        assertTrue(MimeType.isJson(type));
    }

    @ParameterizedTest
    @ValueSource(strings = {"text/html"})
    void isHtml(String type) {
        assertTrue(MimeType.isHtml(type));
    }

    @Test
    void nullString() {
        assertFalse(isBinary((String)null));
        assertFalse(MimeType.isXML((String) null));
        assertFalse( isText((String)null));
        assertFalse(MimeType.isJson((String) null));
        assertFalse(MimeType.isImage((String) null));
        assertFalse(MimeType.isHtml((String) null));
    }

    @Test
    void nullMediaType() {
        assertFalse(isBinary((jakarta.activation.MimeType) null));
        assertFalse(MimeType.isXML((jakarta.activation.MimeType) null));
        assertFalse( isText((jakarta.activation.MimeType)null));
        assertFalse(MimeType.isJson((jakarta.activation.MimeType) null));
        assertFalse(MimeType.isImage((jakarta.activation.MimeType) null));
        assertFalse(MimeType.isHtml((jakarta.activation.MimeType) null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"*/*", "application/*", "application/*; charset=utf-8"})
    void mediaRange(String mediaType) {
        assertTrue(isMediaRange(mediaType));
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "text/plain; charset=utf-8", "application/vnd.api+json", ";", ""})
    void noMediaRange(String mediaType) {
        assertFalse(isMediaRange(mediaType));
    }

    /**
     * Parameters that do not parse don't hide the type: the type and subtype before the first ';' decide.
     */
    @Test
    void typeWithBrokenParametersIsRecognized() {
        assertTrue(MimeType.isXML("application/soap+xml; action=http://x/y"));
        assertTrue(MimeType.isJson("application/json;;foo=bar"));
        assertTrue(MimeType.isXML("application/xml; utf-8"));
        assertTrue(MimeType.isImage("image/png; x=a/b"));
        assertTrue(MimeType.isParsable("application/soap+xml; action=http://x/y"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"image/png,application/json", "json", "application/;charset=utf-8",
            "image/png; charset=utf-8,application/json", "image/png;;a=b, application/json"})
    void typeThatDoesNotParseIsNotParsable(String mediaType) {
        assertFalse(MimeType.isParsable(mediaType));
        assertFalse(MimeType.isJson(mediaType));
    }

    /**
     * A comma inside a quoted parameter value does not separate media types.
     */
    @Test
    void commaInQuotedParameterIsParsable() {
        assertTrue(MimeType.isParsable("application/soap+xml; action=\"urn:a,b\""));
        assertTrue(MimeType.isParsable("application/soap+xml; x=a/b; action=\"urn:a,b\""));
    }

    /**
     * Other parsers may skip the broken parameters and keep the charset, which the type and subtype alone
     * do not carry, as Spring's does for <code>application/json;;charset=utf-8</code>.
     */
    @ParameterizedTest
    @ValueSource(strings = {"application/json;;charset=utf-8", "application/xml; charset=ISO-8859-1; action=http://x/y",
            "application/xml; utf-8; CHARSET = ISO-8859-1", "application/xml; charset=ISO-8859-1; =b",
            "application/xml; \fcharset=ISO-8859-1; =b", "application/xml;;\u000Bcharset=ISO-8859-1",
            "application/xml;;charset\u001F=ISO-8859-1", "application/xml; \u2003charset=ISO-8859-1; =b"})
    void charsetAmongBrokenParametersIsNotParsable(String mediaType) {
        assertFalse(MimeType.isParsable(mediaType));
        assertFalse(MimeType.isXML(mediaType) || MimeType.isJson(mediaType));
    }

    @Test
    void hasMediaType() {
        assertTrue(MimeType.hasMediaType("text/plain", "text/plain"));
        assertTrue(MimeType.hasMediaType("text/plain", "TEXT/Plain; charset=utf-8"));
        assertTrue(MimeType.hasMediaType("text/plain", "text/plain;;foo=bar"));
        assertTrue(MimeType.hasMediaType("text/plain", "text/plain; a=b/c"));
        assertTrue(MimeType.hasMediaType("text/plain", "text/plain; charset=utf-8; charset=iso-8859-1"));
        assertTrue(MimeType.hasMediaType("text/plain", "text/plain (note)"));
        assertFalse(MimeType.hasMediaType("text/plain", "text/html"));
        assertFalse(MimeType.hasMediaType("text/plain", "text/plain;;charset=utf-8"));
        assertFalse(MimeType.hasMediaType("text/plain", "text/plain,application/json"));
        assertFalse(MimeType.hasMediaType("text/plain", null));
    }

    /**
     * Jakarta Activation accepts an empty parameter name, Jakarta Mail does not and so reads no charset.
     * Without a charset, the type alone decides.
     */
    @Test
    void emptyParameterNameWithoutCharsetIsParsable() {
        assertTrue(MimeType.isParsable("application/xml; =b"));
        assertTrue(MimeType.isXML("application/xml; =b"));
    }

    /**
     * Only a parameter named charset with a value counts: not one without '=', which those parsers ignore
     * as well, one inside a quoted value, or one whose name merely starts with charset.
     */
    @ParameterizedTest
    @ValueSource(strings = {"application/json; charset", "application/soap+xml; x=a/b; action=\"urn:a;charset=b\"",
            "application/json;;charsets=a"})
    void parameterThatIsNoCharsetDoesNotCount(String mediaType) {
        assertTrue(MimeType.isParsable(mediaType));
    }

    /**
     * Without its parameters a multipart body cannot be split, so the type alone does not count. Neither
     * does Jakarta Activation accepting an empty parameter name: Jakarta Mail, which splits the body, does not.
     */
    @ParameterizedTest
    @ValueSource(strings = {"multipart/form-data;;boundary=abc",
            "multipart/related; type=\"application/xop+xml\"; start=\"<a>\"; boundary=x; =b"})
    void multipartWithBrokenParametersIsNotParsable(String mediaType) {
        assertFalse(MimeType.isParsable(mediaType));
        assertFalse(MimeType.isMultipart(mediaType));
    }

    /**
     * Whitespace around the '/' parses with Jakarta Mail and Activation alike, so such a body is split
     * into its parts like any other multipart body.
     */
    @ParameterizedTest
    @ValueSource(strings = {"multipart/form-data; boundary=abc", "multipart /form-data; boundary=abc",
            "multipart/ mixed; boundary=abc", "Multipart/Related; boundary=abc"})
    void multipartIsMultipart(String mediaType) {
        assertTrue(MimeType.isMultipart(mediaType));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"application/json", "application/soap+xml; action=http://x/y", "multipartx/mixed; boundary=abc"})
    void otherTypesAreNotMultipart(String mediaType) {
        assertFalse(MimeType.isMultipart(mediaType));
    }

    /**
     * Where a quoted string never closes, nobody can tell whether a later comma or charset belongs to it.
     */
    @ParameterizedTest
    @ValueSource(strings = {"application/xml; a=\"x; charset=ISO-8859-1", "application/xml; a=\"x, application/json",
            "image/png; a=\"x", "application/xml; a=\"x\\"})
    void unterminatedQuoteIsNotParsable(String mediaType) {
        assertFalse(MimeType.isParsable(mediaType));
        assertFalse(MimeType.isXML(mediaType) || MimeType.isImage(mediaType));
    }

    /**
     * The parser keeps the last of repeated parameters; others keep the first and would decode or split
     * the content differently.
     */
    @ParameterizedTest
    @ValueSource(strings = {"application/xml; charset=utf-8; charset=iso-8859-1",
            "application/json; CHARSET=utf-8; charset=\"utf-16\"",
            "multipart/form-data; boundary=a; boundary=b",
            "multipart/related; boundary=abc; type=\"application/xop+xml\"; boundary=ABC",
            "application/soap+xml; action=\"urn:a\"; action=\"urn:b\"",
            "application/soap+xml; action=\"urn:a\"; action=\"urn:b\"; x=a/b",
            "application/soap+xml; action=\"urn:a\"; action=http://x/y",
            "application/soap+xml; action=http://x/y; action=http://x/z"})
    void conflictingParametersAreNotParsable(String mediaType) {
        assertFalse(MimeType.isParsable(mediaType));
    }

    @ParameterizedTest
    @ValueSource(strings = {"image/png; version=1; version=2", "application/octet-stream; a=1; a=2",
            "application/zip; charset=utf-8; charset=iso-8859-1"})
    void conflictingParametersKeepBinary(String mediaType) {
        assertTrue(isBinary(mediaType));
    }

    /**
     * Jakarta Mail, which reads the boundary, the charset, and start and type of multipart/related,
     * decodes the RFC 2231 forms of a parameter and prefers them; most other parsers read only the plain
     * name. None of these values ever needs those forms.
     */
    @ParameterizedTest
    @ValueSource(strings = {"multipart/related; boundary=a; boundary*=''b",
            "multipart/related; boundary*=''b; boundary=a",
            "multipart/form-data; boundary=a; boundary*0=b; boundary*1=c",
            "multipart/form-data; boundary*0=b; boundary*1=c",
            "multipart/form-data; BOUNDARY*0*=''b",
            "application/xml; charset=utf-8; charset*=utf-8''iso-8859-1",
            "application/xml; charset=utf-8; charset*0=iso-8859; charset*1=-1",
            "application/xml; Charset*=utf-8''iso-8859-1",
            "application/soap+xml; action=http://x/y; charset*=utf-8''iso-8859-1",
            "multipart/related; boundary=a; start=\"<root>\"; start*=''%3Cother%3E",
            "multipart/related; boundary=a; start*0=\"<ro\"; start*1=\"ot>\"",
            "multipart/related; boundary=a; type=\"application/xop+xml\"; type*=''text%2Fplain",
            "multipart/related; boundary=a; TYPE*0=text; type*1=\"/xml\""})
    void extendedFormOfParameterReadByJakartaMailIsNotParsable(String mediaType) {
        assertFalse(MimeType.isParsable(mediaType));
    }

    /**
     * Only boundary, charset, start and type count, and only their RFC 2231 forms.
     */
    @ParameterizedTest
    @ValueSource(strings = {"application/xml; title*=utf-8''Gr%C3%BC%C3%9Fe",
            "multipart/form-data; boundary=a; boundary2=b",
            "application/xml; charsets*=x",
            "multipart/related; boundary=a; start-info*=''x; types*=y",
            "application/soap+xml; action=\"urn:a;charset*=b\""})
    void otherExtendedParameterIsParsable(String mediaType) {
        assertTrue(MimeType.isParsable(mediaType));
    }

    /**
     * A repeated parameter with the same value means the same to every parser; charset names ignore case
     * and quotes.
     */
    @ParameterizedTest
    @ValueSource(strings = {"application/xml; charset=utf-8; charset=\"UTF-8\"",
            "multipart/form-data; boundary=abc; boundary=\"abc\"",
            "application/soap+xml; action=\"urn:a;action=urn:b\"",
            "application/soap+xml; action=http://x/y; action=http://x/y"})
    void repeatedParameterWithSameValueIsParsable(String mediaType) {
        assertTrue(MimeType.isParsable(mediaType));
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/json; charset=utf-8", "application/problem+json", "application/vnd.api+json", "APPLICATION/MERGE-PATCH+JSON"})
    void jsonDocument(String mediaType) {
        assertTrue(MimeType.isJsonDocument(mediaType));
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json-seq", "application/x-ndjson", "application/jsonl", "application/xml", "text/plain", "json"})
    void notAJsonDocument(String mediaType) {
        assertFalse(MimeType.isJsonDocument(mediaType));
    }
}
