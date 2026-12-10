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

import com.predic8.membrane.annot.yaml.spel.PropsPropertyAccessor.PropertyPath;
import org.jetbrains.annotations.NotNull;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.core.convert.TypeDescriptor;
import org.springframework.expression.*;
import org.springframework.expression.spel.support.ReflectiveMethodResolver;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.expression.spel.support.StandardTypeConverter;

import java.util.List;
import java.util.Map;

public final class SpELContextFactory {

    private SpELContextFactory() {}

    public static StandardEvaluationContext newContext() {
        return newContext(Map.of());
    }

    /**
     * @param properties values exposed as {@code props} in expressions, e.g. loaded via {@code configuration.propertyPlaceholder}
     */
    public static StandardEvaluationContext newContext(Map<String, String> properties) {
        StandardEvaluationContext ctx = new StandardEvaluationContext(new SpELContext());

        ctx.setTypeLocator(typeName -> {
            throw new EvaluationException("Type references are not allowed in SpEL.");
        });

        ctx.setPropertyAccessors(List.of(new EnvPropertyAccessor(), new PropsPropertyAccessor(properties)));

        // Templates with several #{...} parts convert each part to String on their own.
        final var conversionService = new DefaultConversionService();
        conversionService.addConverter(PropertyPath.class, String.class, PropertyPath::value);
        ctx.setTypeConverter(new StandardTypeConverter(conversionService));

        ctx.setMethodResolvers(List.of(new RootOnlyMethodResolver(SpELContext.class)));

        ctx.setBeanResolver((context, beanName) -> {
            throw new EvaluationException("Bean references are not allowed in SpEL.");
        });

        return ctx;
    }

    static final class RootOnlyMethodResolver implements MethodResolver {
        private final Class<?> allowedRootType;
        private final ReflectiveMethodResolver delegate = new ReflectiveMethodResolver();

        RootOnlyMethodResolver(Class<?> allowedRootType) {
            this.allowedRootType = allowedRootType;
        }

        @Override
        public MethodExecutor resolve(@NotNull EvaluationContext context, @NotNull Object targetObject, @NotNull String name, @NotNull List<TypeDescriptor> argumentTypes) throws AccessException {
            if (!allowedRootType.isInstance(targetObject)) {
                throw new AccessException("Only root functions are allowed in SpEL.");
            }
            return delegate.resolve(context, targetObject, name, argumentTypes);
        }
    }
}
