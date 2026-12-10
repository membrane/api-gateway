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

import com.predic8.membrane.annot.beanregistry.BeanDefinition;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Root YAML location, included local YAML and properties files, and the parsed definition snapshot with the
 * placeholder properties it was loaded with, for recovery.
 */
public record YamlConfigurationSource(String location, List<Path> trackedFiles, List<BeanDefinition> definitionSnapshot,
                                      Map<String, String> placeholderProperties) {

    public YamlConfigurationSource {
        trackedFiles = trackedFiles == null ? List.of() : List.copyOf(trackedFiles);
        definitionSnapshot = copyDefinitions(definitionSnapshot);
        placeholderProperties = placeholderProperties == null ? Map.of() : Map.copyOf(placeholderProperties);
    }

    private static List<BeanDefinition> copyDefinitions(List<BeanDefinition> definitions) {
        if (definitions == null) {
            return List.of();
        }
        return definitions.stream()
                .map(YamlConfigurationSource::copyDefinition)
                .toList();
    }

    private static BeanDefinition copyDefinition(BeanDefinition definition) {
        return new BeanDefinition(
                definition.getKind(),
                definition.getName(),
                definition.getNamespace(),
                definition.getUid(),
                definition.getNode() == null ? null : definition.getNode().deepCopy(),
                definition.getSourceMetadata());
    }
}
