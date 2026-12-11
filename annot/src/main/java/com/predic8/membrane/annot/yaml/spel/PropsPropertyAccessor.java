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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Exposes properties loaded via {@code configuration.propertyPlaceholder} as the map {@code props} in SpEL.
 * <p>
 * SpEL would read {@code props.db.url} as a chain of property accesses, where no step knows whether it is the
 * last one. So {@link #toBracketAccess(String)} first rewrites it to {@code props['db.url']}, which looks up the
 * whole key at once and yields the value or {@code null}. Operators like {@code ==} and {@code ?:} then see plain
 * values. Keys that are not valid identifiers can be read with brackets directly: {@code #{props['db-url']}}.
 */
public final class PropsPropertyAccessor implements PropertyAccessor {

    private static final Pattern PROPS_PATH = Pattern.compile("props((?:\\.[\\p{L}_$][\\p{L}0-9_$]*)+)");

    private final Map<String, String> properties;

    public PropsPropertyAccessor(Map<String, String> properties) {
        this.properties = Map.copyOf(properties);
    }

    /**
     * Rewrites {@code props.a.b} inside {@code #{...}} to {@code props['a.b']}. Text outside of expressions,
     * string literals and paths like {@code env.props.a} are left as they are.
     */
    public static String toBracketAccess(String template) {
        if (!template.contains("props."))
            return template;

        final var out = new StringBuilder(template.length());
        final var matcher = PROPS_PATH.matcher(template);
        var depth = 0; // > 0 inside #{...}, counts nested braces
        var quote = (char) 0;
        for (var i = 0; i < template.length(); i++) {
            final var c = template.charAt(i);
            if (depth == 0) {
                if (template.startsWith("#{", i)) {
                    out.append("#{");
                    depth = 1;
                    i++;
                    continue;
                }
            } else if (quote != 0) {
                if (c == quote)
                    quote = 0; // a doubled quote escapes itself by closing and reopening
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
            } else if (startsPropsPath(template, i, matcher)) {
                out.append("props['").append(matcher.group(1).substring(1)).append("']");
                i = matcher.end() - 1;
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static boolean startsPropsPath(String template, int i, Matcher matcher) {
        if (i > 0) {
            final var before = template.charAt(i - 1);
            if (Character.isJavaIdentifierPart(before) || before == '.' || before == '#')
                return false;
        }
        return matcher.region(i, template.length()).lookingAt();
    }

    @Override
    public Class<?>[] getSpecificTargetClasses() {
        return new Class<?>[]{SpELContext.class};
    }

    @Override
    public boolean canRead(@NotNull EvaluationContext context, Object target, @NotNull String name) {
        return target instanceof SpELContext && "props".equals(name);
    }

    @Override
    public @NotNull TypedValue read(@NotNull EvaluationContext context, Object target, @NotNull String name) throws AccessException {
        if (target instanceof SpELContext)
            return new TypedValue(properties);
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
}
