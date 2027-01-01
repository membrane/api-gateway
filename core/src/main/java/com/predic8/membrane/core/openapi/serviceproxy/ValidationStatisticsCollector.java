/* Copyright 2018 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.openapi.serviceproxy;

import com.predic8.membrane.core.openapi.validators.*;

import java.util.concurrent.*;

import static com.predic8.membrane.core.openapi.serviceproxy.ValidationStatsKey.OVERFLOW;

public class ValidationStatisticsCollector {

    /**
     * Errors that would need a further entry are counted together, see {@link ValidationStatsKey#OVERFLOW}.
     */
    static final int MAX_ENTRIES = 10_000;

    /**
     * Number of errors by key
     */
    private final ConcurrentHashMap<ValidationStatsKey, Long> stats = new ConcurrentHashMap<>();

    public ConcurrentHashMap<ValidationStatsKey, Long> getStats() {
        return stats;
    }

    public void collect(ValidationErrors vc) {
        vc.stream().forEach(validationError -> {
            // synchronized not needed because merge impl is atomic.
            stats.merge(getKey(validationError.getContext()), 1L, Long::sum);
        });
    }

    /**
     * Check and insert are not atomic: threads running in parallel can exceed the limit by one entry each.
     */
    private ValidationStatsKey getKey(ValidationContext ctx) {
        final var key = new ValidationStatsKey(ctx);
        return stats.containsKey(key) || stats.size() < MAX_ENTRIES ? key : OVERFLOW;
    }
}
