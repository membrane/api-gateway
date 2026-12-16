/*
 *  Copyright 2026 predic8 GmbH, www.predic8.com
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package com.predic8.membrane.core.openapi.validators;

import com.fasterxml.jackson.databind.JsonNode;
import com.predic8.membrane.core.openapi.util.SchemaUtil;
import com.predic8.membrane.core.util.xml.parser.XmlParseException;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.XML;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SuppressWarnings({"rawtypes", "unchecked"})
class XmlToJsonConverterTest {

    private XmlToJsonConverter converter;

    @BeforeEach
    void setUp() {
        converter = new XmlToJsonConverter(new OpenAPI());
    }

    @Nested
    class Primitives {

        @Test
        void typedPrimitivesAreConverted() throws Exception {
            String xml = """
                    <order>
                      <id>4711</id>
                      <customer>Anna Müller</customer>
                      <active>true</active>
                      <total>19.99</total>
                    </order>
                    """;
            Schema schema = obj()
                    .addProperty("id", integer())
                    .addProperty("customer", str())
                    .addProperty("active", bool())
                    .addProperty("total", number());

            JsonNode node = converter.convert(xml, schema);

            assertTrue(node.get("id").isIntegralNumber());
            assertEquals(4711, node.get("id").asInt());
            assertEquals("Anna Müller", node.get("customer").asText());
            assertTrue(node.get("active").isBoolean());
            assertTrue(node.get("active").asBoolean());
            assertEquals(19.99, node.get("total").asDouble(), 1e-9);
        }

        @Test
        void numbersAreConvertedExactly() throws Exception {
            final var node = converter.convert("""
                    <order>
                      <total>5.0000000000000000001</total>
                      <count>123456789012345678901234567890</count>
                    </order>
                    """, obj().addProperty("total", number()).addProperty("count", integer()));

            assertEquals(0, new BigDecimal("5.0000000000000000001").compareTo(node.get("total").decimalValue()));
            assertEquals(new BigInteger("123456789012345678901234567890"), node.get("count").bigIntegerValue());
        }

        @Test
        void numberLongerThanMaxLengthIsKeptAsText() throws Exception {
            final var digits = "1".repeat(SchemaUtil.MAX_NUMBER_LENGTH + 1);
            final var node = converter.convert("<order><total>%s</total></order>".formatted(digits),
                    obj().addProperty("total", number()));
            assertTrue(node.get("total").isTextual());
        }

        @Test
        void surroundingWhitespaceIsTrimmed() throws Exception {
            String xml = """
                    <order>
                      <id>   4711   </id>
                      <customer>
                          Anna
                      </customer>
                    </order>
                    """;
            JsonNode node = converter.convert(xml, obj()
                    .addProperty("id", integer())
                    .addProperty("customer", str()));

            assertEquals(4711, node.get("id").asInt());
            assertEquals("Anna", node.get("customer").asText());
        }

        @Test
        void objectWithoutExplicitTypeButPropertiesIsTreatedAsObject() throws Exception {
            // No type set; the converter falls back to "object" because properties exist.
            JsonNode node = converter.convert("<order><id>5</id></order>",
                    new Schema().addProperty("id", integer()));

            assertTrue(node.isObject());
            assertEquals(5, node.get("id").asInt());
        }

        @Test
        void nestedObjectsAreConverted() throws Exception {
            String xml = """
                    <order>
                      <id>1</id>
                      <address>
                        <city>Berlin</city>
                        <zip>10115</zip>
                      </address>
                    </order>
                    """;
            Schema schema = obj()
                    .addProperty("id", integer())
                    .addProperty("address", obj()
                            .addProperty("city", str())
                            .addProperty("zip", integer()));

            JsonNode node = converter.convert(xml, schema);

            assertEquals("Berlin", node.get("address").get("city").asText());
            assertEquals(10115, node.get("address").get("zip").asInt());
        }

        @Test
        void elementNameCanBeOverriddenWithXmlName() throws Exception {
            // JSON property "fullName" is taken from the differently-named XML element <name>.
            String xml = """
                    <person>
                      <name>Jane Doe</name>
                    </person>
                    """;
            Schema schema = obj()
                    .addProperty("fullName", str().xml(new XML().name("name")));

            JsonNode node = converter.convert(xml, schema);

            assertEquals("Jane Doe", node.get("fullName").asText());
            assertFalse(node.has("name"));
        }

        @Test
        void elementNameOverrideAppliesToNestedObjects() throws Exception {
            // The renamed element also carries an object whose own properties are renamed.
            String xml = """
                    <person>
                      <addr>
                        <town>Berlin</town>
                      </addr>
                    </person>
                    """;
            Schema schema = obj()
                    .addProperty("address", obj()
                            .addProperty("city", str().xml(new XML().name("town")))
                            .xml(new XML().name("addr")));

            JsonNode node = converter.convert(xml, schema);

            assertEquals("Berlin", node.get("address").get("city").asText());
        }
    }

    // -----------------------------------------------------------------------
    // Booleans (xs:boolean lexical space: true, false, 1, 0)
    // -----------------------------------------------------------------------

    @Nested
    class Booleans {

        @Test
        void allXmlSchemaBooleanLiteralsAreAccepted() throws Exception {
            assertTrue(boolValueOf("true"));
            assertFalse(boolValueOf("false"));
            assertTrue(boolValueOf("1"));
            assertFalse(boolValueOf("0"));
        }

        @Test
        void numericBooleanBecomesARealBooleanNode() throws Exception {
            JsonNode node = converter.convert("<order><active>1</active></order>",
                    obj().addProperty("active", bool()));

            assertTrue(node.get("active").isBoolean());
            assertTrue(node.get("active").asBoolean());
        }

        @Test
        void numbersOtherThanZeroAndOneAreNotBooleans() throws Exception {
            // Only 0 and 1 are valid xs:boolean literals; 2 stays text so the validator can reject it.
            JsonNode node = converter.convert("<order><active>2</active></order>",
                    obj().addProperty("active", bool()));

            assertFalse(node.get("active").isBoolean());
            assertEquals("2", node.get("active").asText());
        }

        @Test
        void booleanLiteralsAreCaseSensitivePerXsd() throws Exception {
            // xs:boolean is case-sensitive: "True" is not a valid literal and stays text.
            JsonNode node = converter.convert("<order><active>True</active></order>",
                    obj().addProperty("active", bool()));

            assertFalse(node.get("active").isBoolean());
            assertEquals("True", node.get("active").asText());
        }

        private boolean boolValueOf(String literal) throws Exception {
            JsonNode node = converter.convert("<order><active>" + literal + "</active></order>",
                    obj().addProperty("active", bool()));
            assertTrue(node.get("active").isBoolean(), () -> "Expected a boolean for literal '" + literal + "'");
            return node.get("active").asBoolean();
        }
    }

    // -----------------------------------------------------------------------
    // Attributes (xml.attribute = true)
    // -----------------------------------------------------------------------

    @Nested
    class Attributes {

        @Test
        void attributesAreMappedToProperties() throws Exception {
            String xml = """
                    <product sku="A-1" quantity="5">
                      <name>Book</name>
                    </product>
                    """;
            Schema schema = obj()
                    .addProperty("sku", str().xml(new XML().attribute(true)))
                    .addProperty("quantity", integer().xml(new XML().attribute(true)))
                    .addProperty("name", str());

            JsonNode node = converter.convert(xml, schema);

            assertEquals("A-1", node.get("sku").asText());
            assertTrue(node.get("quantity").isIntegralNumber());
            assertEquals(5, node.get("quantity").asInt());
            assertEquals("Book", node.get("name").asText());
        }

        @Test
        void attributeNameCanBeOverriddenWithXmlName() throws Exception {
            // Property "id" is taken from the XML attribute "productId".
            Schema schema = obj()
                    .addProperty("id", integer().xml(new XML().attribute(true).name("productId")));

            JsonNode node = converter.convert("<product productId=\"99\"/>", schema);

            assertEquals(99, node.get("id").asInt());
        }

        @Test
        void missingAttributeIsOmitted() throws Exception {
            Schema schema = obj()
                    .addProperty("id", integer().xml(new XML().attribute(true)));

            JsonNode node = converter.convert("<product/>", schema);

            assertFalse(node.has("id"));
        }

        @Test
        void presentButEmptyAttributeIsKeptAsEmptyString() throws Exception {
            // A present-but-empty attribute must be preserved (as "") rather than dropped like an
            // absent one, so the validator can still apply constraints such as required / minLength.
            Schema schema = obj()
                    .addProperty("sku", str().xml(new XML().attribute(true)));

            JsonNode node = converter.convert("<product sku=\"\"/>", schema);

            assertTrue(node.has("sku"));
            assertEquals("", node.get("sku").asText());
        }
    }

    // -----------------------------------------------------------------------
    // Namespaces
    // -----------------------------------------------------------------------

    @Nested
    class Namespaces {

        @Test
        void defaultNamespaceIsTransparent() throws Exception {
            // Elements in a default namespace have no prefix, so they match by their local name.
            String xml = """
                    <order xmlns="http://example.com/ns">
                      <id>1</id>
                      <customer>Bob</customer>
                    </order>
                    """;
            JsonNode node = converter.convert(xml, obj()
                    .addProperty("id", integer())
                    .addProperty("customer", str()));

            assertEquals(1, node.get("id").asInt());
            assertEquals("Bob", node.get("customer").asText());
        }

        // -------------------------------------------------------------------
        // Prefix-based matching (xml.prefix / a prefix baked into xml.name).
        // The literal qualified tag name decides the match.
        // -------------------------------------------------------------------

        @Nested
        class Prefix {

            @Test
            void prefixedElementsMatchWhenXmlNameContainsThePrefix() throws Exception {
                String xml = """
                        <ns:order xmlns:ns="http://example.com/ns">
                          <ns:id>1</ns:id>
                          <ns:customer>Bob</ns:customer>
                        </ns:order>
                        """;
                Schema schema = obj()
                        .addProperty("id", integer().xml(new XML().name("ns:id")))
                        .addProperty("customer", str().xml(new XML().name("ns:customer")));

                JsonNode node = converter.convert(xml, schema);

                assertEquals(1, node.get("id").asInt());
                assertEquals("Bob", node.get("customer").asText());
            }

            @Test
            void prefixedElementsAreNotMatchedWithoutThePrefixInXmlName() throws Exception {
                // Documents the current (prefix-sensitive) behaviour: the qualified tag name "ns:id"
                // does not match the plain property name "id".
                String xml = """
                        <ns:order xmlns:ns="http://example.com/ns">
                          <ns:id>1</ns:id>
                        </ns:order>
                        """;
                JsonNode node = converter.convert(xml, obj().addProperty("id", integer()));

                assertFalse(node.has("id"));
            }

            @Test
            void namespacedAttributeIsMappedViaQualifiedXmlName() throws Exception {
                String xml = """
                        <product xmlns:ns="http://example.com/ns" ns:code="X1"/>
                        """;
                Schema schema = obj()
                        .addProperty("code", str().xml(new XML().attribute(true).name("ns:code")));

                JsonNode node = converter.convert(xml, schema);

                assertEquals("X1", node.get("code").asText());
            }

            @Test
            void prefixSetInOpenAPIIsCombinedWithLocalName() throws Exception {
                // Idiomatic OpenAPI: the prefix is declared via xml.prefix, the local name via xml.name.
                String xml = """
                        <ns:order xmlns:ns="http://example.com/ns">
                          <ns:id>1</ns:id>
                          <ns:customer>Bob</ns:customer>
                        </ns:order>
                        """;
                Schema schema = obj()
                        .addProperty("id", integer().xml(new XML().prefix("ns").name("id")))
                        .addProperty("customer", str().xml(new XML().prefix("ns").name("customer")));

                JsonNode node = converter.convert(xml, schema);

                assertEquals(1, node.get("id").asInt());
                assertEquals("Bob", node.get("customer").asText());
            }

            @Test
            void prefixSetInOpenAPIWithoutExplicitNameUsesPropertyName() throws Exception {
                // Only xml.prefix is set; the local name defaults to the property name.
                String xml = """
                        <ns:order xmlns:ns="http://example.com/ns">
                          <ns:id>1</ns:id>
                        </ns:order>
                        """;
                Schema schema = obj()
                        .addProperty("id", integer().xml(new XML().prefix("ns")));

                JsonNode node = converter.convert(xml, schema);

                assertEquals(1, node.get("id").asInt());
            }

            @Test
            void prefixSetInOpenAPIAppliesToAttributes() throws Exception {
                String xml = """
                        <product xmlns:ns="http://example.com/ns" ns:code="X1"/>
                        """;
                Schema schema = obj()
                        .addProperty("code", str().xml(new XML().attribute(true).prefix("ns").name("code")));

                JsonNode node = converter.convert(xml, schema);

                assertEquals("X1", node.get("code").asText());
            }

            @Test
            void prefixSetInOpenAPIAppliesToWrappedArrays() throws Exception {
                // Both the wrapper element and its items are namespaced via xml.prefix.
                String xml = """
                        <ns:order xmlns:ns="http://example.com/ns">
                          <ns:items>
                            <ns:item><id>10</id></ns:item>
                            <ns:item><id>11</id></ns:item>
                          </ns:items>
                        </ns:order>
                        """;
                Schema item = obj().addProperty("id", integer());
                Schema schema = obj()
                        .addProperty("items", array(item).xml(new XML().prefix("ns").wrapped(true)));

                JsonNode node = converter.convert(xml, schema);

                JsonNode items = node.get("items");
                assertTrue(items.isArray());
                assertEquals(2, items.size());
                assertEquals(10, items.get(0).get("id").asInt());
                assertEquals(11, items.get(1).get("id").asInt());
            }
        }

        // -------------------------------------------------------------------
        // Namespace-URI matching (xml.namespace). The URI + local name decide
        // the match; the prefix used in the document is irrelevant.
        // -------------------------------------------------------------------

        @Nested
        class Namespace {

            @Test
            void namespaceUriIsMatchedRegardlessOfDocumentPrefix() throws Exception {
                // The spec declares the namespace URI; the document binds it under a *different* prefix.
                // With xml.namespace set, matching is by URI + local name, so the prefix is irrelevant.
                String xml = """
                        <foo:order xmlns:foo="http://example.com/ns">
                          <foo:id>1</foo:id>
                          <foo:customer>Bob</foo:customer>
                        </foo:order>
                        """;
                Schema schema = obj()
                        .addProperty("id", integer().xml(new XML().namespace("http://example.com/ns").name("id")))
                        .addProperty("customer", str().xml(new XML().namespace("http://example.com/ns").name("customer")));

                JsonNode node = converter.convert(xml, schema);

                assertEquals(1, node.get("id").asInt());
                assertEquals("Bob", node.get("customer").asText());
            }

            @Test
            void namespacePrefixIsIgnoredWhenNamespaceUriIsSet() throws Exception {
                // The schema declares prefix "o", but with xml.namespace set the prefix is decorative:
                // matching is by URI, so a document using a *different* prefix still matches.
                String xml = """
                        <x:order xmlns:x="http://example.com/ns">
                          <x:id>1</x:id>
                        </x:order>
                        """;
                Schema schema = obj()
                        .addProperty("id", integer().xml(new XML()
                                .namespace("http://example.com/ns").prefix("o").name("id")));

                JsonNode node = converter.convert(xml, schema);

                assertEquals(1, node.get("id").asInt());
            }

            @Test
            void namespaceUriMatchesDefaultNamespacedElements() throws Exception {
                // Elements live in a default namespace (no prefix); xml.namespace still matches them by URI.
                String xml = """
                        <order xmlns="http://example.com/ns">
                          <id>1</id>
                        </order>
                        """;
                Schema schema = obj()
                        .addProperty("id", integer().xml(new XML().namespace("http://example.com/ns")));

                JsonNode node = converter.convert(xml, schema);

                assertEquals(1, node.get("id").asInt());
            }

            @Test
            void wrongNamespaceUriDoesNotMatch() throws Exception {
                // The element's URI differs from the one declared in the schema -> no match.
                String xml = """
                        <ns:order xmlns:ns="http://other.com/ns">
                          <ns:id>1</ns:id>
                        </ns:order>
                        """;
                Schema schema = obj()
                        .addProperty("id", integer().xml(new XML().namespace("http://example.com/ns").name("id")));

                JsonNode node = converter.convert(xml, schema);

                assertFalse(node.has("id"));
            }

            @Test
            void namespacedAttributeIsMatchedByNamespaceUri() throws Exception {
                // A prefixed attribute is matched by URI + local name, independent of its prefix.
                String xml = """
                        <product xmlns:foo="http://example.com/ns" foo:code="X1"/>
                        """;
                Schema schema = obj()
                        .addProperty("code", str().xml(new XML().attribute(true)
                                .namespace("http://example.com/ns").name("code")));

                JsonNode node = converter.convert(xml, schema);

                assertEquals("X1", node.get("code").asText());
            }

            @Test
            void namespaceUriAppliesToWrappedArrays() throws Exception {
                // Wrapper and items are matched by namespace URI even though the doc uses a different prefix.
                String xml = """
                        <foo:order xmlns:foo="http://example.com/ns">
                          <foo:items>
                            <foo:item><id>10</id></foo:item>
                            <foo:item><id>11</id></foo:item>
                          </foo:items>
                        </foo:order>
                        """;
                Schema item = obj().addProperty("id", integer());
                Schema schema = obj()
                        .addProperty("items", array(item)
                                .xml(new XML().namespace("http://example.com/ns").wrapped(true)));

                JsonNode node = converter.convert(xml, schema);

                JsonNode items = node.get("items");
                assertTrue(items.isArray());
                assertEquals(2, items.size());
                assertEquals(10, items.get(0).get("id").asInt());
                assertEquals(11, items.get(1).get("id").asInt());
            }
        }
    }

    @Nested
    class MixedContent {

        @Test
        void mixedContentWithInlineMarkupIsRejected() {
            // Text interleaved with inline markup cannot be mapped onto a schema -> error.
            assertThrows(MixedContentException.class,
                    () -> converter.convert("<note>Hello <b>World</b>!</note>", str()));
        }

        @Test
        void looseTextNextToChildElementsInObjectIsRejected() {
            // Rejecting this prevents silently dropping the loose text (a validation blind spot).
            String xml = """
                    <comment>
                      this loose text would be dropped
                      <author>Jane</author>
                      more dropped text
                    </comment>
                    """;
            assertThrows(MixedContentException.class,
                    () -> converter.convert(xml, obj().addProperty("author", str())));
        }

        @Test
        void textAfterAChildElementIsRejected() {
            // Position of the significant text does not matter.
            String xml = """
                    <order>
                      <id>1</id>
                      trailing text
                    </order>
                    """;
            assertThrows(MixedContentException.class,
                    () -> converter.convert(xml, obj().addProperty("id", integer())));
        }

        @Test
        void whitespaceBetweenElementsIsNotMixedContent() throws Exception {
            // Indentation / newlines between elements are insignificant and must be accepted.
            String xml = """
                    <order>
                      <id>1</id>
                      <customer>Bob</customer>
                    </order>
                    """;
            JsonNode node = converter.convert(xml, obj()
                    .addProperty("id", integer())
                    .addProperty("customer", str()));

            assertEquals(1, node.get("id").asInt());
            assertEquals("Bob", node.get("customer").asText());
        }

        @Test
        void textOnlyLeafElementIsNotMixedContent() throws Exception {
            // A scalar element whose content is pure text is fine, even with surrounding whitespace.
            JsonNode node = converter.convert("<customer>  Anna  </customer>", str());

            assertEquals("Anna", node.asText());
        }
    }

    // -----------------------------------------------------------------------
    // Repeated elements where a single value is expected
    // -----------------------------------------------------------------------

    @Nested
    class DuplicateElements {

        @Test
        void repeatedSingleValuedElementIsRejected() {
            // <id> appears twice but the schema declares a single integer -> error instead of
            // silently keeping only the first occurrence.
            String xml = """
                    <order>
                      <id>1</id>
                      <id>2</id>
                    </order>
                    """;
            assertThrows(MultipleElementsException.class,
                    () -> converter.convert(xml, obj().addProperty("id", integer())));
        }

        @Test
        void repeatedSingleValuedElementInNestedObjectIsRejected() {
            String xml = """
                    <order>
                      <address><city>A</city></address>
                      <address><city>B</city></address>
                    </order>
                    """;
            Schema schema = obj()
                    .addProperty("address", obj().addProperty("city", str()));

            assertThrows(MultipleElementsException.class,
                    () -> converter.convert(xml, schema));
        }

        @Test
        void repeatedWrapperElementForArrayIsRejected() {
            String xml = """
                    <order>
                      <items><item><id>1</id></item></items>
                      <items><item><id>2</id></item></items>
                    </order>
                    """;
            Schema item = obj().addProperty("id", integer());
            Schema schema = obj()
                    .addProperty("items", array(item).xml(new XML().wrapped(true)));

            assertThrows(MultipleElementsException.class,
                    () -> converter.convert(xml, schema));
        }

        @Test
        void repeatedElementForArrayPropertyIsAllowed() throws Exception {
            // The whole point of an array: multiple occurrences are expected, not rejected.
            String xml = """
                    <order>
                      <tag>red</tag>
                      <tag>green</tag>
                    </order>
                    """;
            Schema schema = obj()
                    .addProperty("tags", array(str().xml(new XML().name("tag"))));

            JsonNode node = converter.convert(xml, schema);

            assertTrue(node.get("tags").isArray());
            assertEquals(2, node.get("tags").size());
        }

        @Test
        void singleOccurrenceIsAccepted() throws Exception {
            JsonNode node = converter.convert("<order><id>1</id></order>",
                    obj().addProperty("id", integer()));

            assertEquals(1, node.get("id").asInt());
        }
    }

    @Nested
    class Arrays {

        @Test
        void wrappedArrayOfObjects() throws Exception {
            String xml = """
                    <order>
                      <items>
                        <item><productId>P10</productId><quantity>2</quantity></item>
                        <item><productId>P11</productId><quantity>1</quantity></item>
                      </items>
                    </order>
                    """;
            Schema item = obj()
                    .addProperty("productId", str())
                    .addProperty("quantity", integer());
            Schema schema = obj()
                    .addProperty("items", array(item).xml(new XML().wrapped(true)));

            JsonNode node = converter.convert(xml, schema);

            JsonNode items = node.get("items");
            assertTrue(items.isArray());
            assertEquals(2, items.size());
            assertEquals("P10", items.get(0).get("productId").asText());
            assertEquals(2, items.get(0).get("quantity").asInt());
            assertEquals("P11", items.get(1).get("productId").asText());
            assertEquals(1, items.get(1).get("quantity").asInt());
        }

        @Test
        void wrappedArrayWrapperNameCanBeOverriddenWithXmlName() throws Exception {
            // The JSON property "products" maps to a wrapper element renamed to <items> via xml.name.
            String xml = """
                    <order>
                      <items>
                        <product><id>10</id></product>
                        <product><id>11</id></product>
                      </items>
                    </order>
                    """;
            Schema item = obj().addProperty("id", integer());
            Schema schema = obj()
                    .addProperty("products", array(item).xml(new XML().name("items").wrapped(true)));

            JsonNode node = converter.convert(xml, schema);

            JsonNode products = node.get("products");
            assertTrue(products.isArray());
            assertEquals(2, products.size());
            assertEquals(10, products.get(0).get("id").asInt());
            assertEquals(11, products.get(1).get("id").asInt());
            assertFalse(node.has("items"));
        }

        @Test
        void unwrappedArrayOfPrimitives() throws Exception {
            String xml = """
                    <order>
                      <tag>red</tag>
                      <tag>green</tag>
                      <tag>blue</tag>
                    </order>
                    """;
            // Items are direct children named "tag"; the item schema carries that name.
            Schema schema = obj()
                    .addProperty("tags", array(str().xml(new XML().name("tag"))));

            JsonNode node = converter.convert(xml, schema);

            JsonNode tags = node.get("tags");
            assertTrue(tags.isArray());
            assertEquals(3, tags.size());
            assertEquals("red", tags.get(0).asText());
            assertEquals("green", tags.get(1).asText());
            assertEquals("blue", tags.get(2).asText());
        }

        @Test
        void wrappedArrayWithMissingWrapperYieldsEmptyArray() throws Exception {
            Schema schema = obj()
                    .addProperty("items", array(str()).xml(new XML().wrapped(true)));

            JsonNode node = converter.convert("<order/>", schema);

            assertTrue(node.get("items").isArray());
            assertEquals(0, node.get("items").size());
        }

        @Test
        void arrayAtRoot() throws Exception {
            // An array schema as the conversion root iterates over all child elements.
            String xml = """
                    <numbers>
                      <a>1</a>
                      <b>2</b>
                      <c>3</c>
                    </numbers>
                    """;
            JsonNode node = converter.convert(xml, array(integer()));

            assertTrue(node.isArray());
            assertEquals(3, node.size());
            assertEquals(1, node.get(0).asInt());
            assertEquals(3, node.get(2).asInt());
        }
    }

    /**
     * The items of an array are converted with the prefixItems schema of their position, otherwise
     * with items. See #3499.
     */
    @Nested
    class PrefixItems {

        @Test
        void wrappedArray() throws Exception {
            final var xml = """
                    <order>
                      <point><v>1</v><v>a</v><v>true</v></point>
                    </order>
                    """;
            final var schema = obj().addProperty("point",
                    prefixArray(bool(), integer(), str()).xml(new XML().wrapped(true)));

            final var point = converter.convert(xml, schema).get("point");

            assertTrue(point.get(0).isIntegralNumber());
            assertTrue(point.get(1).isTextual());
            assertTrue(point.get(2).isBoolean());
        }

        @Test
        void unwrappedArray() throws Exception {
            final var xml = """
                    <order>
                      <point>1</point>
                      <point>2.5</point>
                    </order>
                    """;
            final var schema = obj().addProperty("point", prefixArray(null, integer(), number()));

            final var point = converter.convert(xml, schema).get("point");

            assertTrue(point.get(0).isIntegralNumber());
            assertEquals(2.5, point.get(1).asDouble(), 1e-9);
        }

        @Test
        void unwrappedArrayMatchesTheXmlNameOfThePrefixItem() throws Exception {
            final var xml = """
                    <order>
                      <tag>1</tag>
                      <label>a</label>
                    </order>
                    """;
            final var schema = obj().addProperty("tags", prefixArray(str().xml(new XML().name("label")),
                    integer().xml(new XML().name("tag"))));

            final var tags = converter.convert(xml, schema).get("tags");

            assertEquals(2, tags.size(), tags::toString);
            assertTrue(tags.get(0).isIntegralNumber());
            assertEquals("a", tags.get(1).asText());
        }

        @Test
        void itemsAfterPrefixWithoutItemsStayText() throws Exception {
            final var node = converter.convert("<numbers><a>1</a><b>2</b></numbers>", prefixArray(null, integer()));

            assertTrue(node.get(0).isIntegralNumber());
            assertTrue(node.get(1).isTextual());
        }

        @Test
        void referencedPrefixItem() throws Exception {
            converter = new XmlToJsonConverter(new OpenAPI().components(new Components().addSchemas("Id", integer())));
            final var schema = prefixArray(null, new Schema().$ref("#/components/schemas/Id"));

            assertTrue(converter.convert("<ids><id>7</id></ids>", schema).get(0).isIntegralNumber());
        }
    }

    // -----------------------------------------------------------------------
    // $ref resolution
    // -----------------------------------------------------------------------

    @Nested
    class References {

        @Test
        void rootRefIsResolved() throws Exception {
            Schema order = obj()
                    .addProperty("id", integer())
                    .addProperty("customer", str());
            OpenAPI api = new OpenAPI().components(new Components().addSchemas("Order", order));

            JsonNode node = new XmlToJsonConverter(api)
                    .convert("<order><id>1</id><customer>Bob</customer></order>",
                            new Schema().$ref("#/components/schemas/Order"));

            assertEquals(1, node.get("id").asInt());
            assertEquals("Bob", node.get("customer").asText());
        }

        @Test
        void nestedPropertyRefIsResolved() throws Exception {
            Schema address = obj().addProperty("city", str());
            Schema order = obj()
                    .addProperty("id", integer())
                    .addProperty("address", new Schema().$ref("#/components/schemas/Address"));
            OpenAPI api = new OpenAPI().components(new Components()
                    .addSchemas("Order", order)
                    .addSchemas("Address", address));

            JsonNode node = new XmlToJsonConverter(api)
                    .convert("<order><id>1</id><address><city>Berlin</city></address></order>",
                            new Schema().$ref("#/components/schemas/Order"));

            assertEquals("Berlin", node.get("address").get("city").asText());
        }
    }

    // -----------------------------------------------------------------------
    // Edge cases
    // -----------------------------------------------------------------------

    @Nested
    class EdgeCases {

        @Test
        void nullSchemaFallsBackToTextContent() throws Exception {
            JsonNode node = converter.convert("<value>  hello  </value>", null);

            assertTrue(node.isTextual());
            assertEquals("hello", node.asText());
        }

        @Test
        void invalidIntegerFallsBackToTextSoTheValidatorCanReportIt() throws Exception {
            JsonNode node = converter.convert("<order><id>not-a-number</id></order>",
                    obj().addProperty("id", integer()));

            assertTrue(node.get("id").isTextual());
            assertEquals("not-a-number", node.get("id").asText());
        }

        @Test
        void invalidBooleanFallsBackToText() throws Exception {
            JsonNode node = converter.convert("<order><active>yes</active></order>",
                    obj().addProperty("active", bool()));

            assertFalse(node.get("active").isBoolean());
            assertEquals("yes", node.get("active").asText());
        }

        @Test
        void emptyElementBecomesEmptyString() throws Exception {
            JsonNode node = converter.convert("<order><customer/></order>",
                    obj().addProperty("customer", str()));

            assertTrue(node.has("customer"));
            assertEquals("", node.get("customer").asText());
        }

        @Test
        void missingOptionalElementIsOmitted() throws Exception {
            JsonNode node = converter.convert("<order><id>1</id></order>",
                    obj().addProperty("id", integer()).addProperty("note", str()));

            assertTrue(node.has("id"));
            assertFalse(node.has("note"));
        }

        /**
         * A property of type [string, number] and a pattern of type integer both apply to R. The value has to be
         * converted to a type both accept, whatever the order of the schemas.
         */
        @Test
        void propertyAndPatternShareIntegerWithNumberInEitherOrder() throws Exception {
            final var union = new Schema();
            union.setTypes(new LinkedHashSet<>(List.of("string", "number")));

            final var unionProperty = obj().addProperty("R", union);
            unionProperty.setPatternProperties(Map.of("^R$", integer()));
            final var integerProperty = obj().addProperty("R", integer());
            integerProperty.setPatternProperties(Map.of("^R$", union));

            for (final var schema : List.of(unionProperty, integerProperty)) {
                final var r = converter.convert("<o><R>1</R></o>", schema).get("R");
                assertTrue(r.isIntegralNumber(), r::toString);
                assertEquals(1, r.intValue());
            }
        }

        /**
         * A property of type [string, number] and a pattern of type [integer, number] both accept 1.5, so the value
         * has to be converted to a number, whatever the order of the schemas.
         */
        @Test
        void propertyAndPatternShareNumberInEitherOrder() throws Exception {
            final var stringOrNumber = new Schema();
            stringOrNumber.setTypes(new LinkedHashSet<>(List.of("string", "number")));
            final var integerOrNumber = new Schema();
            integerOrNumber.setTypes(new LinkedHashSet<>(List.of("integer", "number")));

            final var first = obj().addProperty("R", stringOrNumber);
            first.setPatternProperties(Map.of("^R$", integerOrNumber));
            final var second = obj().addProperty("R", integerOrNumber);
            second.setPatternProperties(Map.of("^R$", stringOrNumber));

            for (final var schema : List.of(first, second)) {
                final var r = converter.convert("<o><R>1.5</R></o>", schema).get("R");
                assertTrue(r.isNumber(), r::toString);
                assertEquals(0, new BigDecimal("1.5").compareTo(r.decimalValue()));
            }
        }

        @Test
        void malformedXmlThrows() {
            assertThrows(XmlParseException.class,
                    () -> converter.convert("<order><unclosed>", obj()));
        }

        @Test
        void doctypeIsRejected() {
            String xml = """
                    <!DOCTYPE order [<!ENTITY x "expanded">]>
                    <order><id>1</id></order>
                    """;
            assertThrows(XmlParseException.class,
                    () -> converter.convert(xml, obj().addProperty("id", integer())));
        }
    }

    // -----------------------------------------------------------------------
    // Schema builder helpers
    // -----------------------------------------------------------------------

    private static Schema obj() {
        return new Schema().type("object");
    }

    private static Schema str() {
        return new Schema().type("string");
    }

    private static Schema integer() {
        return new Schema().type("integer");
    }

    private static Schema number() {
        return new Schema().type("number");
    }

    private static Schema bool() {
        return new Schema().type("boolean");
    }

    private static Schema array(Schema items) {
        return new Schema().type("array").items(items);
    }

    private static Schema prefixArray(Schema items, Schema... prefixItems) {
        return new Schema().type("array").prefixItems(List.of(prefixItems)).items(items);
    }
}
