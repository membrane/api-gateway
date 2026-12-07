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

package com.predic8.membrane.core.util.json;

import com.fasterxml.jackson.core.*;
import com.predic8.membrane.core.router.*;

import java.util.function.*;

/**
 * Jackson read limits for JSON in message bodies, set by <code>configuration: jsonLimits</code>.
 * <p>
 * Only the parsers that read request or response bodies use these limits. Everything else (tokens, IdP responses,
 * configuration, stores) keeps Jackson's defaults. The limits are global for the JVM: with several routers, the last
 * one initialized wins.
 * <p>
 * Parsers must not keep a mapper built at class load. They get it from a {@link Limited} at parse time, which
 * rebuilds it when the limits change, e.g. on a configuration reload.
 */
public final class JsonReadLimits {

    private static volatile StreamReadConstraints constraints = StreamReadConstraints.defaults();

    private JsonReadLimits() {
    }

    public static StreamReadConstraints constraints() {
        return constraints;
    }

    /**
     * @param limits the configured limits, or <code>null</code> for Jackson's defaults
     */
    public static void apply(JsonLimits limits) {
        constraints = limits == null ? StreamReadConstraints.defaults() : StreamReadConstraints.builder()
                .maxStringLength(limits.getMaxStringLength())
                .maxNestingDepth(limits.getMaxDepth())
                .build();
    }

    public static void reset() {
        apply(null);
    }

    /**
     * A new factory with the current limits, for code that creates a parser per call.
     */
    public static JsonFactory jsonFactory() {
        return JsonFactory.builder().streamReadConstraints(constraints).build();
    }

    /**
     * @param builder creates the mapper, reader or factory from a factory that carries the limits
     */
    public static <T> Limited<T> limited(Function<JsonFactory, T> builder) {
        return new Limited<>(builder);
    }

    /**
     * Holds an object built from a factory with the current limits, and builds it again when they change.
     */
    public static final class Limited<T> implements Supplier<T> {

        private final Function<JsonFactory, T> builder;
        private volatile Built<T> built;

        private Limited(Function<JsonFactory, T> builder) {
            this.builder = builder;
        }

        @Override
        public T get() {
            final var current = constraints;
            var b = built;
            if (b == null || b.constraints() != current) {
                // A race only builds the object twice; both results carry the same limits.
                b = new Built<>(current, builder.apply(JsonFactory.builder().streamReadConstraints(current).build()));
                built = b;
            }
            return b.value();
        }

        private record Built<T>(StreamReadConstraints constraints, T value) {
        }
    }
}
