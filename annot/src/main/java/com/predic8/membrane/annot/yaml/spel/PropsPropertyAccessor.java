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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.expression.AccessException;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.PropertyAccessor;
import org.springframework.expression.TypedValue;

import java.util.Map;

import static com.predic8.membrane.annot.yaml.spel.PropsPropertyAccessor.Props.INSTANCE;

/**
 * Exposes properties as {@code props} in configuration expressions: {@code #{props.name}}, or
 * {@code #{props['db.url']}} for keys that are not identifiers. A missing key evaluates to {@code null},
 * so {@code #{props.name ?: 'default'}} works.
 * <p>
 * The properties are process-wide, like environment variables: they are set once at startup, e.g. from
 * the files given with {@code --properties}, and are not reloaded.
 */
public final class PropsPropertyAccessor implements PropertyAccessor {

    private static final Logger LOG = LoggerFactory.getLogger(PropsPropertyAccessor.class);

    private static volatile Map<String, String> properties = Map.of();

    /**
     * Replaces the properties available as {@code props}. Call before the configuration is parsed.
     */
    public static void setProperties(Map<String, String> properties) {
        PropsPropertyAccessor.properties = Map.copyOf(properties);
    }

    @Override
    public Class<?>[] getSpecificTargetClasses() {
        return new Class<?>[]{SpELContext.class, Props.class};
    }

    @Override
    public boolean canRead(@NotNull EvaluationContext context, Object target, @NotNull String name) {
        if (target instanceof SpELContext) return "props".equals(name);
        return target instanceof Props;
    }

    @Override
    public @NotNull TypedValue read(@NotNull EvaluationContext context, Object target, @NotNull String name) throws AccessException {
        if (target instanceof SpELContext) {
            return new TypedValue(INSTANCE);
        }
        if (target instanceof Props) {
            final var value = properties.get(name);
            if (value == null) {
                LOG.warn("Property '{}' not found. Note: property lookups are case-sensitive.", name);
            }
            return new TypedValue(value);
        }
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

    public static final class Props {
        static final Props INSTANCE = new Props();
        private Props() {}
    }
}
