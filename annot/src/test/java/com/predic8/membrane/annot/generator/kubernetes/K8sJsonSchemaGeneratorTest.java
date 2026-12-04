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
package com.predic8.membrane.annot.generator.kubernetes;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;

import static com.predic8.membrane.annot.SpringConfigurationXSDGeneratingAnnotationProcessorTest.MC_MAIN_DEMO;
import static com.predic8.membrane.annot.util.CompilerHelper.*;
import static org.junit.jupiter.api.Assertions.*;

class K8sJsonSchemaGeneratorTest {

    @Test
    void idAttributeIsAProperty() throws Exception {
        final var result = compile(splitSources(MC_MAIN_DEMO + """
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="demo", component=true)
                public class DemoElement {
                    @MCAttribute
                    public void setId(String id) {}
                    public String getId() { return null; }
                }
                """), false);
        assertCompilerResult(true, result);

        try (final var is = result.classLoader().getResourceAsStream("com/predic8/membrane/core/config/kubernetes/demo.schema.json")) {
            assertNotNull(is, "demo.schema.json was not generated");
            final JsonNode schema = new ObjectMapper().readTree(is);
            assertTrue(schema.path("properties").has("id"), schema::toString);
        }
    }
}
