/*
 *  Copyright 2022 predic8 GmbH, www.predic8.com
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package com.predic8.membrane.core.openapi.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.HeaderField;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.openapi.OpenAPIParsingException;
import com.predic8.membrane.core.openapi.model.Body;
import com.predic8.membrane.core.openapi.model.InputStreamBody;
import com.predic8.membrane.core.openapi.model.Request;
import com.predic8.membrane.core.openapi.model.Response;
import com.predic8.membrane.core.openapi.validators.ValidationErrors;
import com.predic8.membrane.core.security.SecurityScheme;
import jakarta.mail.internet.ParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.exchange.Exchange.SECURITY_SCHEMES;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.regex.Pattern.compile;

public class Utils {

    private static final Logger LOG = LoggerFactory.getLogger(Utils.class);

    //noinspection
    static final Pattern componentSchemaPattern = compile("#/components/\\w+/(.*)");

    static final Pattern uuidPattern = compile("^[{]?[0-9a-fA-F]{8}-([0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}[}]?$");

    @SuppressWarnings({"RegExpDuplicateCharacterInClass", "RegExpRedundantEscape", "RegExpUnnecessaryNonCapturingGroup"})
    static final Pattern emailPattern = compile("(?:(?:\\r\\n)?[ \\t])*(?:(?:(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*))*@(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*))*|(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*)*\\<(?:(?:\\r\\n)?[ \\t])*(?:@(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*))*(?:,@(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*))*)*:(?:(?:\\r\\n)?[ \\t])*)?(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*))*@(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*))*\\>(?:(?:\\r\\n)?[ \\t])*)|(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*)*:(?:(?:\\r\\n)?[ \\t])*(?:(?:(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*))*@(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*))*|(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*)*\\<(?:(?:\\r\\n)?[ \\t])*(?:@(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*))*(?:,@(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*))*)*:(?:(?:\\r\\n)?[ \\t])*)?(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*))*@(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*))*\\>(?:(?:\\r\\n)?[ \\t])*)(?:,\\s*(?:(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*))*@(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*))*|(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*)*\\<(?:(?:\\r\\n)?[ \\t])*(?:@(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*))*(?:,@(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*))*)*:(?:(?:\\r\\n)?[ \\t])*)?(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\"(?:[^\\\"\\r\\\\]|\\\\.|(?:(?:\\r\\n)?[ \\t]))*\"(?:(?:\\r\\n)?[ \\t])*))*@(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*)(?:\\.(?:(?:\\r\\n)?[ \\t])*(?:[^()<>@,;:\\\\\".\\[\\] \\000-\\031]+(?:(?:(?:\\r\\n)?[ \\t])+|\\Z|(?=[\\[\"()<>@,;:\\\\\".\\[\\]]))|\\[([^\\[\\]\\r\\\\]|\\\\.)*\\](?:(?:\\r\\n)?[ \\t])*))*\\>(?:(?:\\r\\n)?[ \\t])*))*)?;\\s*)");

    //noinspection
    static final Pattern uriPattern = compile("^(([^:/?#]+):)?(//([^/?#]*))?([^?#]*)(\\?([^#]*))?(#(.*))?");

    static final Pattern datePattern = compile("\\d{4}-\\d{2}-\\d{2}");

    static final Pattern iso4217Pattern = compile("^[A-Za-z]{3}$");

    static final Pattern iso639Pattern = compile("^[a-z]{2}(-[A-Z]{2})?$");

    static final Pattern iso639_1Pattern = Pattern.compile("^[a-zA-Z]{2}$");

    static final Pattern BCP47_PATTERN = Pattern.compile("^[A-Za-z0-9]{1,10}(?:-[A-Za-z0-9]{1,10})*+$");

    static final Pattern ipv4Pattern = compile("^(([01]?\\d\\d?|2[0-4]\\d|25[0-5])\\.){3}([01]?\\d\\d?|2[0-4]\\d|25[0-5])$");

    static final Pattern ipv6Pattern = Pattern.compile("^(?!.*(::.*::))(?=.*:.*:)[0-9A-Fa-f:]+$");

    static final Pattern hostnamePattern = Pattern.compile("^(?=.{1,253}$)(?:(?!-)[a-z0-9-]{1,63}(?<!-)\\.)+[a-z]{2,63}$");

    // The possessive quantifiers (*+) match without recursion. Java's regex engine recurses for every repetition of
    // a group otherwise, and overflows the stack on long values.
    private static final String JSON_POINTER = "(?:/(?:[^~/]++|~[01])*+)*+";

    static final Pattern jsonPointerPattern = compile("^%s$".formatted(JSON_POINTER));

    static final Pattern relativeJsonPointerPattern = compile("^(0|[1-9][0-9]*)(#|%s)$".formatted(JSON_POINTER));

    static final Pattern globalTradeItemNumberPattern = compile("^\\d{13}$");

    static final Pattern iso3166Alpha2Pattern = compile("^[a-zA-Z]{2}$");

    static final Pattern durationPattern = compile("^P[0-9YMWDTHS]+$");

    // DateTimeFormatter is thread safe!
    static final DateTimeFormatter dateFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
    static final DateTimeFormatter dateTimeFormat = DateTimeFormatter.ISO_DATE_TIME;

    private Utils() {}

    /**
     * Follows {@code $ref}s, also chained ones, to the object that is not a reference.
     *
     * @param getRef     the {@code $ref} of an object, or null if it is not a reference
     * @param components the components the references point into, e.g. {@code components.responses}
     * @throws OpenAPIParsingException if a reference is circular or cannot be resolved
     */
    public static <T> T resolveRef(T object, Function<T, String> getRef, Supplier<Map<String, T>> components) {
        final var visited = new HashSet<String>();
        var current = object;
        for (var ref = getRef.apply(current); ref != null; ref = getRef.apply(current)) {
            if (!visited.add(ref))
                throw new OpenAPIParsingException("Circular reference %s.".formatted(ref));
            final var named = components.get();
            current = named == null ? null : named.get(getComponentLocalNameFromRef(ref));
            if (current == null)
                throw new OpenAPIParsingException("Reference %s cannot be resolved.".formatted(ref));
        }
        return current;
    }

    public static String getComponentLocalNameFromRef(String ref) {
        try {
            Matcher matcher = componentSchemaPattern.matcher(ref);

            //noinspection ResultOfMethodCallIgnored
            matcher.find();

            return matcher.group(1);
        } catch (Exception e) {
            throw new RuntimeException("Please check consistency of OpenAPI description!");
        }
    }

    public static InputStream stringToInputStream(String s) {
        return new ByteArrayInputStream(s.getBytes(UTF_8));
    }

    public static String inputStreamToString(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        for (int len; (len = is.read(buf)) != -1 ;) {
            bos.write(buf,0,len);
        }
        return bos.toString(UTF_8);
    }

    public static boolean isValidUUID(String s) {
        return uuidPattern.matcher(s).matches();
    }

    public static boolean isValidEMail(String s) {
        return emailPattern.matcher(s).matches();
    }

    public static boolean isValidUri(String s) {
        Matcher m = uriPattern.matcher(s);

        if(!m.matches())
            return false;

        String authority = m.group(2);
        String path = m.group(5);

        return authority != null && path != null;
    }

    public static boolean isValidDate(String s) {
        try {
            java.time.LocalDate.parse(s, dateFormat);
            return datePattern.matcher(s).matches(); // Because 2022-1-19 is fine with DateFormat
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isValidDuration(String s) {
        return durationPattern.matcher(s).matches();
    }

    public static boolean isValidIp(String s) {
        return ipv4Pattern.matcher(s).matches();
    }

    public static boolean isValidIpV6(String s) {
        return ipv6Pattern.matcher(s).matches();
    }

    public static boolean isValidHostname(String s) {
        return hostnamePattern.matcher(s).matches();
    }

    public static boolean isValidJsonPointer(String s) {
        return jsonPointerPattern.matcher(s).matches();
    }

    public static boolean isValidRelativeJsonPointer(String s) {
        return relativeJsonPointerPattern.matcher(s).matches();
    }

    public static boolean isValidGlobalTradeItemNumber(String s) {
        return globalTradeItemNumberPattern.matcher(s).matches();
    }

    public static boolean isValidIso3166Alpha2(String s) {
        return iso3166Alpha2Pattern.matcher(s).matches();
    }

    public static boolean isValidIso4217(String s) {
        return iso4217Pattern.matcher(s).matches();
    }

    public static boolean isValidIso639(String s) {
        return iso639Pattern.matcher(s).matches();
    }

    public static boolean isValidIso639_1(String s) {
        return iso639_1Pattern.matcher(s).matches();
    }

    public static boolean isValidBCP47(String s) {
        return BCP47_PATTERN.matcher(s).matches();
    }

    public static boolean isValidDateTime(String s) {
        try {
            LocalDate.parse(s, dateTimeFormat);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Converts an object to a BigDecimal.
     * @param obj the object to be converted
     * @return the converted BigDecimal
     * @throws NumberFormatException if the conversion fails
     */
    public static BigDecimal convertToBigDecimal(Object obj) throws NumberFormatException {
        if (obj instanceof JsonNode jn) {
            // Not using double prevents from losing fractions
            return new BigDecimal(jn.asText());
        }
        if (obj instanceof String s) {
            return new BigDecimal(s);
        }
        return (BigDecimal) obj;
    }

    /**
     * Checks exact divisibility without expanding a compact exponent into a huge integer quotient.
     *
     * @param value the value to check
     * @param multiple the positive divisor, as required by OpenAPI's multipleOf keyword
     */
    public static boolean isMultipleOf(BigDecimal value, BigDecimal multiple) {
        if (value.signum() == 0)
            return true;

        final var numerator = value.unscaledValue().abs();
        final var denominator = multiple.unscaledValue().abs();
        // The quotient is numerator * 10^scaleDifference / denominator. Use long because the
        // difference of two valid BigDecimal scales can overflow int.
        final var scaleDifference = (long) multiple.scale() - value.scale();
        if (scaleDifference >= 0) {
            final var powerRemainder = BigInteger.TEN.modPow(BigInteger.valueOf(scaleDifference), denominator);
            return numerator.mod(denominator).multiply(powerRemainder).mod(denominator).signum() == 0;
        }

        // A nonzero coefficient with p digits cannot contain 10^p as a factor. Only construct a
        // power of ten when its size is bounded by the coefficient already present in the input.
        if (-scaleDifference >= value.precision())
            return false;
        final var scaledDenominator = denominator.multiply(BigInteger.TEN.pow((int) -scaleDifference));
        return numerator.mod(scaledDenominator).signum() == 0;
    }

    public static String joinByComma(Collection<String> l) {
        return String.join(",", l);
    }

    public static boolean areThereErrors(ValidationErrors ve) {
        if (ve == null)
            return false;
        return !ve.isEmpty();
    }

    public static <T extends Body> Request<T> getOpenapiValidatorRequest(Exchange exc) throws ParseException {
        // Same path as routing: path parameters (";...") and duplicate slashes must not change the matched operation
        Request<T> request = new Request<>(exc.getRequest().getMethod(), exc.getRequest().getRoutingPath());
        // Every field line is kept, so that all of them are validated
        for (final var field : exc.getRequest().getHeader().getAllHeaderFields()) {
            request.getHeaders().add(field.getHeaderName().toString(), field.getValue());
        }
        if (exc.getRequest().getHeader().getContentType() != null) {
            request.mediaType(exc.getRequest().getHeader().getContentType());
        }
        final var requestBody = getBodyDecoded(exc.getRequest());
        if (requestBody != null) {
            request.body(requestBody);
        }
        if (exc.getProperty(SECURITY_SCHEMES) != null) {
            //noinspection unchecked
            request.setSecuritySchemes((List<SecurityScheme>) exc.getProperty(SECURITY_SCHEMES));
        }
        return request;
    }

    public static <T extends Body> Response<T> getOpenapiValidatorResponse(Exchange exc) throws ParseException {
        Response<T> response = Response.statusCode(exc.getResponse().getStatusCode());

        // Every field line is kept, so that all of them are validated
        for (final var field : exc.getResponse().getHeader().getAllHeaderFields()) {
            response.getHeaders().add(field.getHeaderName().toString(), field.getValue());
        }

        if (exc.getResponse().getHeader().getContentType() != null) {
            response.mediaType(exc.getResponse().getHeader().getContentType());
        }

        final var responseBody = getBodyDecoded(exc.getResponse());
        if (responseBody != null) {
            response.body(responseBody);
        }
        return response;
    }

    /**
     * Decides lazily whether a body without Content-Length (e.g. chunked) or with a Content-Encoding is empty,
     * see {@link InputStreamBody#isEmpty()}: reading it waits for the first bytes of a streamed body.
     *
     * @return the decoded body, or null if the message has no body
     */
    private static InputStreamBody getBodyDecoded(Message message) {
        if (message.isBodyEmpty())
            return null;
        return new InputStreamBody(message.getBodyAsStreamDecoded(), e -> new ReadingBodyException(e, message));
    }

    /**
     * e.g. for header value "mediatype "application/json; charset=utf-8" this function should return
     * "application/json" only.
     *
     */
    public static String getMediaTypeFromContentTypeHeader(String str) {
        if (str == null)
            return null;

        if (str.indexOf(';') == -1)
            return str;

        return str.substring(0,str.indexOf(';'));
    }

    public static <T> void setFieldIfNotNull(Map<String,T> m, String name, T v) {
        if (v != null)
            m.put(name,v);
    }

    public static String normalizeForId(String s) {
        return s.replaceAll("\\W+","-").toLowerCase();
    }

    /**
     * Safe alternative of Class.getResourceAsStream() that can handle spaces in the base path.
     * @param obj Object reference of caller. Usually set to `this` of the caller.
     * @param location Location of the resource. E.g. /foo
     * @return InputStream of resource.
     * @throws FileNotFoundException when resource not found.
     */
    public static InputStream getResourceAsStream(Object obj, String location) throws FileNotFoundException {
        try {
            InputStream is = obj.getClass().getResourceAsStream(new URI(location).getPath());
            if (is == null) {
                throw new FileNotFoundException("Resource " + location + " not found");
            }
            return is;
        } catch (URISyntaxException e) {
            LOG.error(e.getMessage());
            throw new RuntimeException(e);
        }
    }
}