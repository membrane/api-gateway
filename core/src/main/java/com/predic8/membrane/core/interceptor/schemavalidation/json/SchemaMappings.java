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

package com.predic8.membrane.core.interceptor.schemavalidation.json;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.annot.Required;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@MCElement(name = "schemaMappings")
public class SchemaMappings {

    private List<Schema> schemas = new ArrayList<>();

    public Map<String, String> getSchemaMap() {
        Map<String, String > referenceSchemas = new HashMap<>();
        schemas.forEach(schema ->  referenceSchemas.put(schema.getId(), schema.getLocation()));
        return referenceSchemas;
    }

    @Required
    @MCChildElement
    public void setSchemas(List<Schema> schemas) {
        this.schemas = schemas;
    }

    public List<Schema> getSchemas() {
        return schemas;
    }

    @MCElement(name = "schema")
    public static class Schema {
        private String id;

        private String location;

        /**
         * @description The URI under which the main schema references this schema, e.g. in a <code>$ref</code>.
         * The schema is then loaded from <code>location</code> instead.
         * @example https://example.com/schemas/address.json
         */
        @MCAttribute
        public void setId(String id) {
            this.id = id;
        }

        public String getId() {
            return id;
        }

        @MCAttribute
        public void setLocation(String location) {
            this.location = location;
        }

        public String getLocation() {
            return location;
        }
    }
}
