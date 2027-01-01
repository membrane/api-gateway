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

package com.predic8.membrane.core.openapi.serviceproxy;

import com.predic8.membrane.core.openapi.validators.ValidationContext;
import com.predic8.membrane.core.openapi.validators.ValidationContext.ValidatedEntityType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Map;

import static com.predic8.membrane.core.openapi.serviceproxy.ValidationStatisticsCollector.MAX_ENTRIES;
import static com.predic8.membrane.core.openapi.validators.ValidationContext.ValidatedEntityType.QUERY_PARAMETER;
import static com.predic8.membrane.core.openapi.validators.ValidationErrors.error;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ValidationStatisticsCollectorTest {

    private final ValidationStatisticsCollector collector = new ValidationStatisticsCollector();

    @Test
    void labelsNameTheDeclaredParts() {
        collect(context().schemaType("integer").complexType("Pet").entityType(QUERY_PARAMETER).entity("limit"));

        assertEquals(Map.of(
                "method", "GET",
                "uritemplate", "/pets/{id}",
                "schematype", "integer",
                "complextype", "Pet",
                "entitytype", "QUERY_PARAMETER",
                "entity", "limit"), singleLabels());
    }

    @Test
    void differentParametersAreCountedSeparately() {
        collect(context().entityType(QUERY_PARAMETER).entity("limit"));
        collect(context().entityType(QUERY_PARAMETER).entity("offset"));
        collect(context().entityType(QUERY_PARAMETER).entity("offset"));

        assertEquals(2, collector.getStats().size());
        assertEquals(3, total());
    }

    @Test
    void pathAndJsonPointerAreNotPartOfTheKey() {
        collect(context().path("/pets/a").addJSONpointerSegment("a"));
        collect(context().path("/pets/b").addJSONpointerSegment("b"));

        assertEquals(1, collector.getStats().size());
        assertEquals(2, total());
    }

    @ParameterizedTest
    @EnumSource(value = ValidatedEntityType.class, names = {"PATH", "METHOD", "MEDIA_TYPE"})
    void entityFromTheMessageIsNotPartOfTheKey(ValidatedEntityType type) {
        collect(context().entityType(type).entity("a"));
        collect(context().entityType(type).entity("b"));

        assertEquals("", singleLabels().get("entity"));
        assertEquals(type.name(), singleLabels().get("entitytype"));
    }

    @Test
    void unknownMethodsShareOneEntry() {
        collect(context().method("FOO"));
        collect(context().method("BAR"));

        assertEquals("other", singleLabels().get("method"));
    }

    @Test
    void contextWithoutValues() {
        collect(new ValidationContext());

        assertEquals("other", singleLabels().get("method"));
    }

    @Test
    void numberOfEntriesIsLimited() {
        for (int i = 0; i < MAX_ENTRIES + 10; i++)
            collect(context().uriTemplate("/" + i));

        assertEquals(MAX_ENTRIES + 1, collector.getStats().size()); // One more for the errors above the limit
        assertEquals(MAX_ENTRIES + 10, total());

        // Known entries are still counted after the limit is reached
        collect(context().uriTemplate("/0"));
        assertEquals(MAX_ENTRIES + 1, collector.getStats().size());
        assertEquals(2, collector.getStats().entrySet().stream()
                .filter(e -> "/0".equals(e.getKey().getLabels().get("uritemplate")))
                .findFirst().orElseThrow().getValue());
    }

    @Test
    void countsBeyondTheIntegerRange() {
        collect(context());
        collector.getStats().replaceAll((key, count) -> (long) Integer.MAX_VALUE);

        collect(context());

        assertEquals(Integer.MAX_VALUE + 1L, total());
    }

    private static ValidationContext context() {
        return new ValidationContext().method("GET").path("/pets/1").uriTemplate("/pets/{id}");
    }

    private void collect(ValidationContext ctx) {
        collector.collect(error(ctx, "invalid"));
    }

    private Map<String, String> singleLabels() {
        assertEquals(1, collector.getStats().size());
        return collector.getStats().keySet().iterator().next().getLabels();
    }

    private long total() {
        return collector.getStats().values().stream().mapToLong(Long::longValue).sum();
    }
}
