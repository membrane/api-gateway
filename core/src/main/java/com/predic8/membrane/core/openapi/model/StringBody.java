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

package com.predic8.membrane.core.openapi.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.util.json.JsonReadLimits.Limited;

import java.io.IOException;

import static com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS;
import static com.predic8.membrane.core.util.json.JsonReadLimits.limited;
import static java.nio.charset.StandardCharsets.UTF_8;

public class StringBody implements Body {

    private static final Limited<ObjectMapper> om = limited(factory -> new ObjectMapper(factory).enable(FAIL_ON_TRAILING_TOKENS));

    private final String payload;

    public StringBody(String s) {
        payload=s;
    }

    public String getPayload() {
        return payload;
    }

    @Override
    public String asString() {
        return payload;
    }

    @Override
    public boolean isEmpty() {
        return payload.isEmpty();
    }

    @Override
    public JsonNode getJson() throws IOException {
        return om.get().readValue(payload, JsonNode.class);
    }

    @Override
    public byte[] asBytes() {
        return payload.getBytes(UTF_8);
    }
}
