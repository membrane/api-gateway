/* Copyright 2024 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.grease.strategies;

import com.predic8.membrane.core.util.json.JsonReadLimits.Limited;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.http.*;
import jakarta.activation.MimeTypeParseException;
import org.slf4j.*;

import java.io.*;
import java.util.*;
import java.util.function.*;

import static com.predic8.membrane.core.util.json.JsonReadLimits.limited;
import static com.predic8.membrane.core.http.MimeType.isJson;
import static com.predic8.membrane.core.util.json.JsonUtil.readJson;
import static java.nio.charset.StandardCharsets.UTF_8;

@MCElement(name = "greaseJson", component = false)
public class JsonGrease extends Greaser {

    private static final Limited<ObjectMapper> om = limited(ObjectMapper::new);
    private static final Logger log = LoggerFactory.getLogger(JsonGrease.class);

    boolean shuffleFields = true;
    boolean additionalProperties = true;

    @Override
    protected boolean process(Message msg) {
        try {
            final var json = readJson(msg);

            // ObjectNode.equals() ignores the field order, so compare the serialized JSON
            final var original = om.get().writeValueAsBytes(json);
            if (additionalProperties) {
                processJson(json, JsonGrease::injectField);
            }
            if (shuffleFields) {
                processJson(json, JsonGrease::shuffleNodeFields);
            }
            final var greased = om.get().writeValueAsBytes(json);
            if (Arrays.equals(original, greased))
                return false;

            msg.setBodyContent(greased);
            correctCharset(msg);
            return true;
        } catch (IOException e) {
            log.info("Failed to read JSON body ", e);
            return false;
        }
    }

    /**
     * The rewritten body is UTF-8. A charset that says something else would make receivers that use it misread the
     * body. A missing charset stays missing: JSON defines none (RFC 8259, section 11).
     */
    private static void correctCharset(Message msg) {
        final var declared = msg.getHeader().getCharset();
        if (declared == null || declared.equalsIgnoreCase(UTF_8.name()))
            return;
        try {
            // Unlike Jakarta Mail's ContentType, this does not fold long values into several lines
            final var contentType = new jakarta.activation.MimeType(msg.getHeader().getContentType());
            contentType.setParameter("charset", UTF_8.name());
            msg.getHeader().setContentType(contentType.toString());
        } catch (MimeTypeParseException e) {
            log.debug("Not correcting the charset of unparseable Content-Type {}", msg.getHeader().getContentType());
        }
    }

    @Override
    protected boolean isApplicable(Message msg) {
        return isJson(msg.getHeader().getContentType());
    }

    @Override
    protected String getGreaseChanges() {
        return (shuffleFields ? "JSON fields shuffled" : "") +
                (shuffleFields && additionalProperties ? ", " : "") +
                (additionalProperties ? "Added random JSON fields" : "");
    }

    static private void injectField(ObjectNode node) {
        // Keep a field of the application that has the same name
        if (!node.has("grease"))
            node.put("grease", "Field added by Membrane's Grease plugin");
    }

    /**
     * Applies the action to every object in the JSON, including objects in arrays.
     */
    static void processJson(JsonNode node, Consumer<ObjectNode> action) {
        if (node instanceof ObjectNode object)
            action.accept(object);
        node.forEach(child -> processJson(child, action));
    }

    static void shuffleNodeFields(ObjectNode objectNode) {
        // With fewer than two fields there is no other order
        if (objectNode.size() < 2)
            return;
        List<String> fieldsOrdered = new ArrayList<>();
        objectNode.fieldNames().forEachRemaining(fieldsOrdered::add);
        List<String> fields = new ArrayList<>(fieldsOrdered);
        while (fields.equals(fieldsOrdered)) {
            Collections.shuffle(fields);
        }
        ObjectNode shuffledNode = om.get().createObjectNode();
        for (String field : fields) {
            shuffledNode.set(field, objectNode.get(field));
        }
        objectNode.removeAll();
        objectNode.setAll(shuffledNode);
    }

    @MCAttribute
    public void setAdditionalProperties(boolean additionalProperties) {
        this.additionalProperties = additionalProperties;
    }

    @MCAttribute
    public void setShuffleFields(boolean shuffleFields) {
        this.shuffleFields = shuffleFields;
    }

    @SuppressWarnings("unused")
    public boolean isAdditionalProperties() {
        return additionalProperties;
    }

    @SuppressWarnings("unused")
    public boolean isShuffleFields() {
        return shuffleFields;
    }
}
