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

package com.predic8.membrane.core.prettifier;

import com.predic8.membrane.core.util.json.JsonReadLimits.Limited;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.*;
import org.slf4j.*;

import java.io.*;
import java.nio.charset.*;

import static com.predic8.membrane.core.util.json.JsonReadLimits.limited;
import static com.fasterxml.jackson.core.json.JsonReadFeature.*;

public class JSONPrettifier implements Prettifier {

    private static final Logger log = LoggerFactory.getLogger(JSONPrettifier.class);

    /**
     * For JSON the gateway itself provides: OAuth2 metadata, <code>template</code> and <code>static</code> output.
     */
    private static final ObjectMapper om = lenient(JsonMapper.builder());

    /**
     * For message bodies, which follow <code>configuration: jsonLimits</code>.
     */
    private static final Limited<ObjectMapper> bodyMapper = limited(factory -> lenient(JsonMapper.builder(factory)));

    public static final JSONPrettifier INSTANCE = new JSONPrettifier();

    private JSONPrettifier() {
    }

    /**
     * Assumes UTF-8 encoding cause it is JSON.
     * @return byte[] always UTF-8 encoded
     */
    @Override
    public byte[] prettify(byte[] c, Charset charset) {
        try {
            return om.writerWithDefaultPrettyPrinter().writeValueAsBytes(om.readTree(c));
        } catch (IOException e) {
            log.debug("Failed to prettify JSON. Returning input unmodified.", e);
            return c;
        }
    }

    /**
     * Assumes UTF-8 encoding cause it is JSON.
     * @return byte[] always UTF-8 encoded
     */
    @Override
    public byte[] prettify(InputStream is, Charset charset) throws IOException {
        final var mapper = bodyMapper.get();
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(mapper.readTree(is));
    }

    private static ObjectMapper lenient(JsonMapper.Builder builder) {
        return builder
                .enable(ALLOW_JAVA_COMMENTS)
                .enable(ALLOW_TRAILING_COMMA)
                .enable(ALLOW_SINGLE_QUOTES)
                .enable(ALLOW_UNQUOTED_FIELD_NAMES)
                .build();
    }
}
