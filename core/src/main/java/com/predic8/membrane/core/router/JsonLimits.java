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

package com.predic8.membrane.core.router;

import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.util.*;

import static com.fasterxml.jackson.core.StreamReadConstraints.*;

/**
 * @description <p>Limits for parsing JSON in request and response bodies, for every API. These parts of Membrane use
 * them:</p>
 * <ul>
 * <li>OpenAPI validation (<code>openapi</code>)</li>
 * <li><code>validator</code> with a JSON Schema</li>
 * <li>JSONPath and SpEL expressions, and <code>jsonPath()</code> in Groovy expressions</li>
 * <li><code>groovy</code>, <code>javascript</code> and <code>template</code></li>
 * <li><code>json2Xml</code>, <code>json2Soap</code> and <code>wsdl2openapi</code></li>
 * <li><code>beautifier</code></li>
 * <li><code>sqlInjectionProtection</code></li>
 * <li><code>jsonRPCProtection</code>, <code>mcpProtection</code> and <code>membraneMCPServer</code></li>
 * <li><code>graphQLProtection</code></li>
 * <li><code>llmGateway</code></li>
 * <li><code>greaser</code></li>
 * <li><code>kubernetesValidation</code></li>
 * </ul>
 * <p>Raise them for APIs that send large values, e.g. files as Base64 strings. Higher limits weaken the protection
 * against oversized JSON for all APIs; use <code>jsonProtection</code>, globally or in single APIs, for stricter
 * limits.</p>
 * @yaml <pre><code>
 * configuration:
 *   jsonLimits:
 *     maxStringLength: 100000000
 *     maxDepth: 1000
 * </code></pre>
 */
@MCElement(name = "jsonLimits")
public class JsonLimits {

    private int maxStringLength = DEFAULT_MAX_STRING_LEN;
    private int maxDepth = DEFAULT_MAX_DEPTH;

    public int getMaxStringLength() {
        return maxStringLength;
    }

    /**
     * @description Maximum length of a single string value in characters. Keys keep their own default limit.
     * @default 20000000
     */
    @MCAttribute
    public void setMaxStringLength(int maxStringLength) {
        this.maxStringLength = positive("maxStringLength", maxStringLength);
    }

    public int getMaxDepth() {
        return maxDepth;
    }

    /**
     * @description Maximum nesting depth of objects and arrays.
     * @default 1000
     */
    @MCAttribute
    public void setMaxDepth(int maxDepth) {
        this.maxDepth = positive("maxDepth", maxDepth);
    }

    private static int positive(String name, int value) {
        if (value < 1)
            throw new ConfigurationException("jsonLimits: %s must be at least 1, but is %d.".formatted(name, value));
        return value;
    }
}
