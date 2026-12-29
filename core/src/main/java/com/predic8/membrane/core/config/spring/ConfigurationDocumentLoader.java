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

package com.predic8.membrane.core.config.spring;

import org.springframework.beans.factory.xml.DefaultDocumentLoader;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

/**
 * Reads Membrane's own XML configuration without the entity size limits of the JDK.
 * <p>
 * Java 24 lowered both limits to 100,000 characters. They also apply to the schemas a document is
 * validated against, and Membrane's generated schema is much larger. The limits are lifted for this
 * parser only: the configuration is trusted, the XML in messages is not.
 */
public class ConfigurationDocumentLoader extends DefaultDocumentLoader {

    private static final String JDK_XML_MAX_GENERAL_ENTITY_SIZE_LIMIT = "jdk.xml.maxGeneralEntitySizeLimit";
    private static final String JDK_XML_TOTAL_ENTITY_SIZE_LIMIT = "jdk.xml.totalEntitySizeLimit";

    /** The JAXP limits read 0 as "no limit". */
    private static final String NO_LIMIT = "0";

    @Override
    protected DocumentBuilderFactory createDocumentBuilderFactory(int validationMode, boolean namespaceAware) throws ParserConfigurationException {
        final var factory = super.createDocumentBuilderFactory(validationMode, namespaceAware);
        liftIfSupported(factory, JDK_XML_MAX_GENERAL_ENTITY_SIZE_LIMIT);
        liftIfSupported(factory, JDK_XML_TOTAL_ENTITY_SIZE_LIMIT);
        return factory;
    }

    private static void liftIfSupported(DocumentBuilderFactory factory, String limit) {
        try {
            factory.setAttribute(limit, NO_LIMIT);
        } catch (IllegalArgumentException ignore) {
            // Not the JDK's parser, e.g. Xerces in a servlet container. It does not have these limits.
        }
    }
}
