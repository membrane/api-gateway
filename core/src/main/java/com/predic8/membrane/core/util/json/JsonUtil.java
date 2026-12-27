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

package com.predic8.membrane.core.util.json;

import static com.predic8.membrane.core.util.json.JsonReadLimits.limited;
import com.predic8.membrane.core.util.json.JsonReadLimits.Limited;
import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.util.MessageUtil;
import com.predic8.membrane.core.util.text.TextUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.CharConversionException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.util.Optional;

import static com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS;
import static com.fasterxml.jackson.databind.cfg.JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static java.util.Optional.empty;

public class JsonUtil {

    private static final Logger log = LoggerFactory.getLogger(JsonUtil.class);


    private static final Limited<ObjectMapper> om = limited(ObjectMapper::new);

    /**
     * Keeps decimals as sent. Without STRIP_TRAILING_BIGDECIMAL_ZEROES disabled, 100.0 would become 1E+2.
     */
    private static final Limited<ObjectMapper> exactDecimals = limited(factory -> JsonMapper.builder(factory)
            .enable(USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .build());

    private static final JsonNodeFactory FACTORY = JsonNodeFactory.instance;

    /**
     * Transforms a scalar value like:
     * - 1 => NumberNode
     * - foo => TextNode
     * - true => BooleanNode
     * - null => NullNode
     * into a JsonNode. Strings are not quoted!
     *
     * @param value String with a JSON scalar value
     * @return Parameter as JsonNode
     */
    public static JsonNode scalarAsJson(String value) {
        if (value == null) return FACTORY.nullNode();

        // Be lenient towards accidental whitespace in query strings
        value = value.trim();
        switch (value) {
            case "true" -> {
                return FACTORY.booleanNode(true);
            }
            case "false" -> {
                return FACTORY.booleanNode(false);
            }
            case "null" -> {
                return FACTORY.nullNode();
            }
        }

        // integer?
        try {
            if (!value.contains(".") && !value.contains("e") && !value.contains("E")) {
                BigInteger bi = new BigInteger(value);
                if (bi.compareTo(BigInteger.valueOf(Integer.MIN_VALUE)) >= 0
                    && bi.compareTo(BigInteger.valueOf(Integer.MAX_VALUE)) <= 0) {
                    return FACTORY.numberNode(bi.intValue());
                }
                if (bi.compareTo(BigInteger.valueOf(Long.MIN_VALUE)) >= 0
                    && bi.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) <= 0) {
                    return FACTORY.numberNode(bi.longValue());
                }
                return FACTORY.numberNode(bi);
            }
        } catch (NumberFormatException ignore) { /* try decimal */ }

        // decimal?
        try {
            // reject NaN/Infinity-equivalents (BigDecimal won’t parse them anyway)
            return FACTORY.numberNode(new BigDecimal(value));
        } catch (NumberFormatException ignore) { /* fall through */ }

        return FACTORY.textNode(value);
    }

    /**
     * Escapes a reference token of a JSON Pointer as defined by RFC 6901: ~ becomes ~0, then / becomes ~1.
     *
     * @param segment raw, unescaped segment, e.g. a property name
     * @return segment to append to a JSON Pointer after a /
     */
    public static String escapeJsonPointerSegment(String segment) {
        return segment.replace("~", "~0").replace("/", "~1");
    }

    /**
     * Reads exactly one JSON value. Plain Jackson ignores input after the first value, and with
     * FAIL_ON_TRAILING_TOKENS its message names Jackson types; this reports that case, and every other syntax error,
     * as plain text with line and column.
     *
     * @param json text that should hold one JSON value
     * @return the value, or a {@link MissingNode} if the text is empty or only whitespace
     * @throws InvalidJsonException if the text is not valid JSON or holds more than one value
     */
    public static JsonNode readSingleValue(String json) throws InvalidJsonException {
        final var mapper = om.get();
        try (final var parser = mapper.createParser(json)) {
            return readSingleValue(mapper, parser);
        } catch (InvalidJsonException e) {
            throw e;
        } catch (IOException e) {
            // A parser over a String has no I/O that could fail.
            throw new UncheckedIOException(e);
        }
    }

    private static JsonNode readSingleValue(ObjectMapper mapper, JsonParser parser) throws IOException {
        final var node = readValue(mapper, parser);
        if (node == null)
            return MissingNode.getInstance();
        final var after = locationOfInputAfterValue(parser);
        if (after != null)
            throw invalidJson("input after the JSON value", after, null);
        return node;
    }

    private static JsonNode readValue(ObjectMapper mapper, JsonParser parser) throws IOException {
        try {
            return mapper.readTree(parser);
        } catch (JsonProcessingException e) {
            // An end-of-input message embeds the start marker as "[Source: REDACTED (...); line: 1, column: 1]".
            final var problem = e.getOriginalMessage().replaceAll("\\[Source: .*?; line: ", "[line: ");
            throw invalidJson(problem, e.getLocation(), e);
        } catch (NumberFormatException e) {
            // Jackson throws this for an exponent that BigDecimal cannot hold
            throw invalidJson("number out of range", parser.currentLocation(), e);
        }
    }

    /** @return where input after the value starts, or null if only whitespace follows it */
    private static JsonLocation locationOfInputAfterValue(JsonParser parser) throws IOException {
        try {
            return parser.nextToken() == null ? null : parser.currentTokenLocation();
        } catch (JsonProcessingException e) {
            // Not even a token, e.g. a ']' that closes nothing
            return e.getLocation() != null ? e.getLocation() : parser.currentLocation();
        }
    }

    private static InvalidJsonException invalidJson(String problem, JsonLocation location, Throwable cause) {
        if (location == null)
            return new InvalidJsonException("Invalid JSON: %s".formatted(problem), cause);
        return new InvalidJsonException("Invalid JSON: %s at line %d, column %d"
                .formatted(problem, location.getLineNr(), location.getColumnNr()), cause);
    }

    /**
     * Get JSON object from message body.
     * The caller must deal with the possibility that the body is not a JSON object or
     * there are parsing errors.
     * @param jsonString String with a JSON body
     * @return JSON object or empty if the body is not a JSON object or there are parsing errors
     */
    public static Optional<ObjectNode> getJsonObject(String jsonString) {
        try {
            var node = om.get().readTree(jsonString);
            if (node instanceof ObjectNode on) {
                return Optional.of(on);
            }
            log.debug("Expected JSON Object but got: {}",node.getNodeType());
        } catch (Exception e) {
            log.debug("Error reading JSON: {}", e.getMessage());
        }
        return empty();
    }

    /**
     * Returns the decoded body of a JSON message as text. The encoding (UTF-8, UTF-16 or UTF-32) is
     * detected from the content, see {@link TextUtil#detectEncoding(BufferedInputStream)}, and a
     * <code>charset</code> parameter is ignored: JSON defines none (RFC 8259, section 11), and JSON
     * parsers, e.g. Jackson, read the bytes the same way.
     *
     * Malformed byte sequences are rejected rather than replaced with U+FFFD, so the text is exactly what
     * the bytes say.
     *
     * @throws InvalidJsonException if the body is not text in the detected encoding
     * @throws ReadingBodyException if the body cannot be read or decoded
     */
    public static String getJsonText(Message msg) throws InvalidJsonException {
        // getContent() refuses a body too large for one array, and the bytes are decoded in place, without a second copy
        final var bytes = MessageUtil.getContent(msg);
        final Charset charset;
        final int start;
        try (var in = new BufferedInputStream(new ByteArrayInputStream(bytes))) {
            charset = TextUtil.detectEncoding(in);
            start = bytes.length - in.available(); // after a byte order mark
        } catch (IOException e) {
            throw new ReadingBodyException(e, msg);
        }
        try {
            // A new decoder reports malformed input instead of replacing it
            return charset.newDecoder().decode(ByteBuffer.wrap(bytes, start, bytes.length - start)).toString();
        } catch (CharacterCodingException e) {
            throw new InvalidJsonException("Invalid JSON: malformed %s".formatted(charset.name()), e);
        }
    }

    /**
     * Reads the decoded body of a message as exactly one JSON value, with the same errors as
     * {@link #readSingleValue(String)}. The body is parsed from the stream, without a copy as text, and again on
     * every call. The encoding (UTF-8, UTF-16 or UTF-32) is detected from the content. Decimals keep their precision
     * and trailing zeros.
     * <p>
     * The Content-Type is not checked; callers that depend on it use {@link Message#isJSON()} first.
     * <p>
     * Malformed UTF-16 may be replaced with U+FFFD instead of being rejected. Code that checks a body before it is
     * forwarded should parse {@link #getJsonText(Message)} instead.
     *
     * @return the value, or a {@link MissingNode} if the body is empty or only whitespace
     * @throws InvalidJsonException if the body is not valid JSON or holds more than one value
     * @throws ReadingBodyException if the body cannot be read or decoded
     */
    public static JsonNode readJson(Message msg) throws InvalidJsonException {
        final var mapper = exactDecimals.get();
        try (final var parser = mapper.createParser(msg.getBodyAsStreamDecoded())) {
            return readSingleValue(mapper, parser);
        } catch (InvalidJsonException e) {
            throw e;
        } catch (CharConversionException e) {
            // Jackson reports malformed UTF-32 this way, not as a JsonProcessingException
            throw new InvalidJsonException("Invalid JSON: malformed encoding", e);
        } catch (IOException e) {
            throw new ReadingBodyException(e, msg);
        }
    }

    /**
     * Get JSON object from message body.
     * The caller must deal with the possibility that the body is not a JSON object or
     * there are parsing errors.
     * @param msg With a JSON body
     * @return JSON object or empty if the body is not a JSON object or there are parsing errors
     */
    public static Optional<ObjectNode> getJsonObject(Message msg) {
       return getJsonObjectFromSteam(msg.getBodyAsStreamDecoded());
    }

    private static Optional<ObjectNode> getJsonObjectFromSteam(InputStream obj) {
        try {
            var node = om.get().readTree(obj);
            if (node instanceof ObjectNode on) {
                return Optional.of(on);
            }
            log.debug("Expected JSON Object but got: {}",node.getNodeType());
        } catch (Exception e) {
            log.debug("Error reading JSON: {}", e.getMessage());
        }
        return empty();
    }


    public static void setJsonBody(Message msg, ObjectNode json) {
        try {
            if (!msg.isJSON()) {
                msg.getHeader().setContentType(APPLICATION_JSON);
            }
            msg.setBodyContent(om.get().writeValueAsBytes(json));
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }
}
