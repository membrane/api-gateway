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
import org.slf4j.*;

import java.io.*;
import java.util.*;
import java.util.function.*;

import static com.predic8.membrane.core.util.json.JsonReadLimits.limited;
import static com.predic8.membrane.core.http.MimeType.isJson;

@MCElement(name = "greaseJson", component = false)
public class JsonGrease extends Greaser {

    private static final Limited<ObjectMapper> om = limited(ObjectMapper::new);
    private static final Logger log = LoggerFactory.getLogger(JsonGrease.class);

    boolean shuffleFields = true;
    boolean additionalProperties = true;

    @Override
    protected Message process(Message msg) {
        try {
            ObjectNode json = (ObjectNode) om.get().readTree(msg.getBody().getContentAsStream());
            if (additionalProperties) {
                processJson(json, JsonGrease::injectField);
            }
            if (shuffleFields) {
                processJson(json, JsonGrease::shuffleNodeFields);
            }
            msg.setBodyContent(om.get().writeValueAsBytes(json));

            return msg;
        } catch (IOException e) {
            log.info("Failed to read JSON body ", e);
            return msg;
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
        node.put("grease", "Field added by Membrane's Grease plugin");
    }

    static void processJson(ObjectNode jsonNode, Consumer<ObjectNode> action) {
        action.accept(jsonNode);
        jsonNode.fieldNames().forEachRemaining(fieldName -> {
            JsonNode childNode = jsonNode.get(fieldName);
            if (childNode.isObject()) {
                processJson((ObjectNode) childNode, action);
            } else if (childNode.isArray()) {
                ArrayNode arrayNode = (ArrayNode) childNode;
                arrayNode.forEach(arrayElement -> {
                    if (arrayElement.isObject()) {
                        processJson((ObjectNode) arrayElement, action);
                    }
                });
            }
        });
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
