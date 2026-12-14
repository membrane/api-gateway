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

package com.predic8.membrane.annot.yaml.error;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.annot.yaml.ParsingContext;
import org.junit.jupiter.api.Test;

import static com.predic8.membrane.annot.yaml.error.LineYamlErrorRenderer.renderErrorReport;
import static org.junit.jupiter.api.Assertions.assertEquals;

class LineYamlErrorRendererTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * A scalar list item, e.g. an entry under {@code include:}, is written on the same line as the
     * marker and must still be marked.
     */
    @Test
    void marksScalarListItem() throws Exception {
        final var node = MAPPER.readTree("""
                {"include": ["first.apis.yaml", "missing.apis.yaml"]}
                """);
        final var pc = new ParsingContext(null, null, null, node, "$.include", "1");
        assertEquals("""
                Config:
                  include:
                  - "first.apis.yaml"
                > - "missing.apis.yaml\"""", withoutColors(renderErrorReport(pc)));
    }

    private static String withoutColors(String report) {
        return report.replaceAll("\u001B\\[[0-9;]*m", "");
    }
}
