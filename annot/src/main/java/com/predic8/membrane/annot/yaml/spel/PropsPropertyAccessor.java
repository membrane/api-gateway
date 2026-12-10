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
package com.predic8.membrane.annot.yaml.spel;

import org.jetbrains.annotations.NotNull;
import org.springframework.expression.AccessException;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.PropertyAccessor;
import org.springframework.expression.TypedValue;

import java.util.Map;

/**
 * Exposes properties loaded via {@code configuration.propertyPlaceholder} as {@code props} in SpEL.
 * <p>
 * SpEL reads {@code props.db.url} as a chain of property accesses, so each step returns a
 * {@link PropertyPath} for the key collected so far. A path whose key neither exists nor
 * prefixes an existing key reads as {@code null}, and so does every step after it, so
 * {@code #{props.db.url ?: 'default'}} works even if no key starts with {@code db.}.
 * Keys that are not valid identifiers can be read with brackets: {@code #{props['db-url']}}.
 */
public final class PropsPropertyAccessor implements PropertyAccessor {

    private final PropertyPath root;

    public PropsPropertyAccessor(Map<String, String> properties) {
        this.root = new PropertyPath(Map.copyOf(properties), "");
    }

    /**
     * {@code null}: SpEL only offers a {@code null} target to accessors without specific target classes,
     * and reading through {@code null} is what keeps a missing path {@code null} until {@code ?:}.
     */
    @Override
    public Class<?>[] getSpecificTargetClasses() {
        return null;
    }

    @Override
    public boolean canRead(@NotNull EvaluationContext context, Object target, @NotNull String name) {
        if (target instanceof SpELContext) return "props".equals(name);
        return target == null || target instanceof PropertyPath;
    }

    @Override
    public @NotNull TypedValue read(@NotNull EvaluationContext context, Object target, @NotNull String name) throws AccessException {
        if (target == null)
            return TypedValue.NULL;
        if (target instanceof SpELContext)
            return new TypedValue(root);
        if (target instanceof PropertyPath path)
            return new TypedValue(path.child(name));
        throw new AccessException("Unsupported target: " + target);
    }

    @Override
    public boolean canWrite(@NotNull EvaluationContext context, Object target, @NotNull String name) {
        return false;
    }

    @Override
    public void write(@NotNull EvaluationContext context, Object target, @NotNull String name, Object newValue) throws AccessException {
        throw new AccessException("Writing is not supported.");
    }

    /**
     * The property key collected so far while SpEL walks {@code props.a.b.c}.
     */
    public record PropertyPath(Map<String, String> properties, String key) {

        PropertyPath child(String name) {
            final var childKey = key.isEmpty() ? name : key + "." + name;
            if (properties.containsKey(childKey) || hasKeyWithPrefix(childKey + "."))
                return new PropertyPath(properties, childKey);
            return null;
        }

        private boolean hasKeyWithPrefix(String prefix) {
            return properties.keySet().stream().anyMatch(k -> k.startsWith(prefix));
        }

        public String value() {
            return properties.get(key);
        }

        @Override
        public @NotNull String toString() {
            return String.valueOf(value());
        }
    }
}
