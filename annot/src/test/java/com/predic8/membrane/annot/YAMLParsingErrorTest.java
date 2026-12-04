/* Copyright 2025 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.annot;

import com.predic8.membrane.annot.util.CompilerHelper;
import com.predic8.membrane.annot.util.CompilerResult;
import com.predic8.membrane.annot.yaml.ConfigurationParsingException;
import com.predic8.membrane.common.ExceptionUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static com.predic8.membrane.annot.SpringConfigurationXSDGeneratingAnnotationProcessorTest.MC_MAIN_DEMO;
import static com.predic8.membrane.annot.util.CompilerHelper.*;
import static org.junit.jupiter.api.Assertions.*;

public class YAMLParsingErrorTest {

    @Test
    void topLevelWrong() {
        var sources = splitSources(MC_MAIN_DEMO + """
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="demo", topLevel=true, component=false)
                public class DemoElement {
                }
                """);
        var result = compile(sources, false);
        assertCompilerResult(true, result);

        try {
            parseYAML(result, """
                    wrong: {}
                    """);
            fail();
        } catch (RuntimeException e) {
            var pc = getCause(e).getParsingContext();
            assertEquals("$", pc.getPath());
            assertEquals("wrong", pc.getKey());
        }
    }

    @Test
    void secondLevelWrongField() {
        var sources = splitSources(MC_MAIN_DEMO + """
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="demo", topLevel=true, component=false)
                public class DemoElement {
                }
                """);
        var result = compile(sources, false);
        assertCompilerResult(true, result);

        try {
            parseYAML(result, """
                    demo:
                        wrong: {}
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.demo", pc.getPath());
            assertEquals("wrong", pc.getKey());
        }
    }

    @Test
    void attribute() {
        var sources = splitSources(MC_MAIN_DEMO + """
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="demo", topLevel=true, component=false)
                public class DemoElement {
                    @MCAttribute
                    public void setAttr(int attr) {
                    }
                }
                """);
        var result = compile(sources, false);
        assertCompilerResult(true, result);

        try {
            parseYAML(result, """
                    demo:
                        attr: "no a number"
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.demo", pc.getPath());
            assertEquals("attr", pc.getKey());
        }

        try {
            parseYAML(result, """
                    demo:
                        attr: 2
                        wrong: 1
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.demo", pc.getPath());
            assertEquals("wrong", pc.getKey());
        }
    }

    @Test
    void attributeSetterExceptionMessageSurfaces() {
        var sources = splitSources(MC_MAIN_DEMO + """
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="demo", topLevel=true, component=false)
                public class DemoElement {
                    @MCAttribute
                    public void setAttr(String attr) {
                        throw new IllegalArgumentException("attr \\"" + attr + "\\" is invalid.");
                    }
                }
                """);
        var result = compile(sources, false);
        assertCompilerResult(true, result);

        try {
            parseYAML(result, """
                    demo:
                        attr: "wrong"
                    """);
            fail();
        } catch (RuntimeException e) {
            // The setter's IllegalArgumentException gets wrapped in InvocationTargetException by
            // reflection; PropertyBinder must unwrap it so the real message surfaces instead of
            // InvocationTargetException's own null getMessage(). ConfigurationParsingException
            // now carries the setter's exception as its cause, so look for it directly rather
            // than via getCause()'s root-cause search, which would walk past it to the setter's
            // exception itself.
            var c = findConfigurationParsingException(e);
            assertEquals("attr \"wrong\" is invalid.", c.getMessage());
            assertEquals("attr \"wrong\" is invalid.", c.getCause().getMessage());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"port: 2000", "ssl: { protocol: TLSv1.3 }", "items: [ { item: { value: a } } ]"})
    void excludedInheritedKeyIsInvalid(String setting) {
        final var result = compile(splitSources(MC_MAIN_DEMO + EXCLUDED_INHERITED_SOURCES), false);
        assertCompilerResult(true, result);
        final var key = setting.substring(0, setting.indexOf(':'));

        final var e = assertThrows(RuntimeException.class, () -> parseYAML(result, """
                demo:
                    %s
                """.formatted(setting)));

        final var c = getCause(e);
        assertEquals("Invalid field '%s' in demo".formatted(key), c.getMessage());
        assertEquals("$.demo", c.getParsingContext().getPath());
        assertEquals(key, c.getParsingContext().getKey());
    }

    @Test
    void inheritedKeyThatIsNotExcludedIsValid() {
        final var result = compile(splitSources(MC_MAIN_DEMO + EXCLUDED_INHERITED_SOURCES), false);
        assertCompilerResult(true, result);

        assertDoesNotThrow(() -> parseYAML(result, """
                demo:
                    label: a
                """));
    }

    @Test
    void excludedInheritedChildCannotBeReferenced() {
        final var result = compile(splitSources(MC_MAIN_DEMO + EXCLUDED_INHERITED_SOURCES), false);
        assertCompilerResult(true, result);

        final var e = assertThrows(RuntimeException.class, () -> parseYAML(result, """
                components:
                  tls:
                    ssl:
                      protocol: TLSv1.3
                ---
                demo:
                  $ref: "#/components/tls"
                """));

        final var c = findConfigurationParsingException(e);
        assertTrue(c.getMessage().startsWith("Referenced component '#/components/tls' (type 'ssl') is not allowed"), c.getMessage());
    }

    /**
     * The setter of a child of an abstract type has no key of its own: the keys are those of the subclasses.
     */
    @Test
    void inheritedChildWithoutKeyOfItsOwnIsValid() {
        final var result = compile(splitSources(MC_MAIN_DEMO + EXCLUDED_INHERITED_SOURCES), false);
        assertCompilerResult(true, result);

        assertDoesNotThrow(() -> parseYAML(result, """
                demo:
                    tcp: {}
                """));
    }

    @Test
    void inheritedChildWithoutKeyOfItsOwnCanBeReferenced() {
        final var result = compile(splitSources(MC_MAIN_DEMO + EXCLUDED_INHERITED_SOURCES), false);
        assertCompilerResult(true, result);

        assertDoesNotThrow(() -> parseYAML(result, """
                components:
                  transport:
                    tcp: {}
                ---
                demo:
                  $ref: "#/components/transport"
                """));
    }

    @Test
    void excludedInheritedKeyIsNotRequired() {
        final var result = compile(splitSources(MC_MAIN_DEMO + EXCLUDED_INHERITED_SOURCES), false);
        assertCompilerResult(true, result);

        assertDoesNotThrow(() -> parseYAML(result, """
                demo: {}
                """));
    }

    private static final String EXCLUDED_INHERITED_SOURCES = """
            package com.predic8.membrane.demo;
            import com.predic8.membrane.annot.*;
            import java.util.List;
            public abstract class Base {
                @Required
                @MCAttribute
                public void setPort(int port) {}
                @MCAttribute
                public void setLabel(String label) {}
                @MCChildElement(order = 1)
                public void setSslParser(SslElement ssl) {}
                @MCChildElement(order = 2)
                public void setItems(List<ItemElement> items) {}
                @MCChildElement(order = 3)
                public void setTransport(Transport transport) {}
            }
            ---
            package com.predic8.membrane.demo;
            public abstract class Transport {
            }
            ---
            package com.predic8.membrane.demo;
            import com.predic8.membrane.annot.*;
            @MCElement(name="tcp")
            public class TcpTransport extends Transport {
            }
            ---
            package com.predic8.membrane.demo;
            import com.predic8.membrane.annot.*;
            @MCElement(name="ssl")
            public class SslElement {
                @MCAttribute
                public void setProtocol(String protocol) {}
            }
            ---
            package com.predic8.membrane.demo;
            import com.predic8.membrane.annot.*;
            @MCElement(name="item", component=false)
            public class ItemElement {
                @MCAttribute
                public void setValue(String value) {}
            }
            ---
            package com.predic8.membrane.demo;
            import com.predic8.membrane.annot.*;
            @MCElement(name="demo", topLevel=true, component=false, excludeInherited = {"port", "ssl", "items"})
            public class DemoElement extends Base {
            }
            """;

    private static ConfigurationParsingException findConfigurationParsingException(Throwable t) {
        while (t != null) {
            if (t instanceof ConfigurationParsingException e)
                return e;
            t = t.getCause();
        }
        throw new AssertionError("No ConfigurationParsingException in cause chain.");
    }

    @Test
    void noEnvelope() {
        var sources = splitSources(MC_MAIN_DEMO + """
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                import java.util.List;
                @MCElement(name="demo", noEnvelope=true, topLevel=true, component=false)
                public class DemoElement {
                    @MCChildElement
                    public void setChildren(List<Child1Element> children) {
                
                    }
                }
                ---
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="child1")
                public class Child1Element {
                
                    @MCAttribute
                    public void setAttr(int attr) {
                    }
                }
                """);
        var result = compile(sources, false);
        assertCompilerResult(true, result);

        try {
            parseYAML(result, """
                    demo:
                        - attr: foo
                        - attr: 6
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.demo[0]", pc.getPath());
            assertEquals("attr", pc.getKey());
        }

        try {
            parseYAML(result, """
                    demo:
                        foo: 2
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.demo", pc.getPath());
            assertNull(pc.getKey());
        }
    }

    @Test
    void requiredChild() {
        var sources = splitSources(MC_MAIN_DEMO + """
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="demo", topLevel=true, component=false)
                public class DemoElement {
                    @Required
                    @MCChildElement
                    public void setChild(ChildElement child) {
                    }
                }
                ---
                package com.predic8.membrane.demo;
                public abstract class ChildElement {
                }
                ---
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="a")
                public class Child1Element extends ChildElement {
                }
                ---
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="b")
                public class Child2Element extends ChildElement {
                }
                """);
        var result = CompilerHelper.compile(sources, false);
        assertCompilerResult(true, result);

        try {
            parseYAML(result, """
                    demo: {}
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.demo", pc.getPath());
            assertNull(pc.getKey());
        }

        try {
            parseYAML(result, """
                    demo:
                        a: {}
                        b: {}
                        c: {}
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.demo", pc.getPath());
            assertEquals("c", pc.getKey());
        }
    }

    @Test
    void listItem() {
        var sources = splitSources(MC_MAIN_DEMO + """
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                import java.util.List;
                @MCElement(name="demo")
                public class DemoElement {
                    List<ChildElement> children;
                
                    public List<ChildElement> getChildren() {
                        return children;
                    }
                
                    @MCChildElement
                    public void setChildren(List<ChildElement> children) {
                        this.children = children;
                    }
                }
                ---
                package com.predic8.membrane.demo;
                public abstract class ChildElement {
                }
                ---
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="a")
                public class Child1Element extends ChildElement {
                }
                ---
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="b")
                public class Child2Element extends ChildElement {
                }
                """);
        var result = CompilerHelper.compile(sources, false);
        assertCompilerResult(true, result);

        try {
            parseYAML(result, """
                    demo:
                        children:
                           - a: {}
                           - b: {}
                           - c: {}
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.demo.children[2].c", pc.getPath());
            assertNull(pc.getKey());
        }

        try {
            parseYAML(result, """
                    demo:
                        children:
                           wrong: 1
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.demo.children", pc.getPath());
            assertNull(pc.getKey());
        }
    }

    @Test
    void noEnvelopeListItemWithNonListChild() {
        var sources = splitSources(MC_MAIN_DEMO + """
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                import java.util.List;
                
                @MCElement(name="demo", noEnvelope=true, topLevel=true, component=false)
                public class DemoElement {
                    List<Child1Element> children;
                
                    public List<Child1Element> getChildren() { return children; }
                
                    @MCChildElement
                    public void setChildren(List<Child1Element> children) { this.children = children; }
                }
                ---
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                
                @MCElement(name="child1", component=false)
                public class Child1Element {
                    String attr;
                    ValidatorElement validator;
                
                    public String getAttr() { return attr; }
                    public ValidatorElement getValidator() { return validator; }
                
                    @MCAttribute
                    public void setAttr(String attr) { this.attr = attr; }
                
                    @MCChildElement
                    public void setValidator(ValidatorElement validator) { this.validator = validator; }
                }
                ---
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                
                @MCElement(name="validator", component=false)
                public class ValidatorElement {
                    String type;
                
                    public String getType() { return type; }
                
                    @MCAttribute
                    public void setType(String type) { this.type = type; }
                }
                """);

        var result = CompilerHelper.compile(sources, false);
        assertCompilerResult(true, result);

        try {
            parseYAML(result, """
                    demo:
                      - attr: here
                        validator:
                          type: regex
                      - attr: here2
                        validator:
                          type: notNull
                          wrong: 1
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.demo[1].validator", pc.getPath());
            assertEquals("wrong", pc.getKey());
        }

        try {
            parseYAML(result, """
                    demo:
                      - attr: here
                        wrong: 1
                        validator:
                          type: regex
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.demo[0]", pc.getPath());
            assertEquals("wrong", pc.getKey());
        }

        try {
            parseYAML(result, """
                    demo:
                        wrong: 1
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.demo", pc.getPath());
            assertNull(pc.getKey());
        }
    }

    @Test
    void otherAttributesKeyWithDotWrongFieldRendersErrorReport() throws Exception {
        var result = compileMethodMapSources();

        try {
            parseYAML(result, """
                    api:
                      methods:
                        'rpc.echo':
                          wrong: 1
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.api.methods['rpc.echo']", pc.getPath());
            assertEquals("wrong", pc.getKey());

            String report = c.getFormattedReport();
            assertTrue(report.contains("rpc.echo"));
            assertTrue(report.contains("wrong"));
        }
    }

    @Test
    void otherAttributesKeyWithQuoteWrongFieldRendersErrorReport() throws Exception {
        var result = compileMethodMapSources();

        try {
            parseYAML(result, """
                    api:
                      methods:
                        "rpc'echo":
                          wrong: 1
                    """);
            fail();
        } catch (RuntimeException e) {
            var c = getCause(e);
            var pc = c.getParsingContext();
            assertEquals("$.api.methods['rpc\\'echo']", pc.getPath());
            assertEquals("wrong", pc.getKey());

            String report = c.getFormattedReport();
            assertTrue(report.contains("rpc'echo"));
            assertTrue(report.contains("wrong"));
        }
    }

    @Test
    void otherAttributesMapValueUsesLocalContextForChildren() throws Exception {
        var result = compileMethodMapSources();

        var registry = parseYAML(result, """
                api:
                  methods:
                    'rpc.echo':
                      params:
                        location: tmp.schema.json
                """);

        Object api = registry.getBeans().stream()
                .filter(bean -> bean.getClass().getSimpleName().equals("ApiElement"))
                .findFirst()
                .orElseThrow();

        Object methodDefinitions = api.getClass().getMethod("getMethods").invoke(api);
        @SuppressWarnings("unchecked")
        Map<String, Object> methods = (Map<String, Object>) methodDefinitions.getClass().getMethod("getMethods").invoke(methodDefinitions);

        Object method = methods.get("rpc.echo");
        assertNotNull(method);

        Object params = method.getClass().getMethod("getParams").invoke(method);
        assertNotNull(params);
        assertEquals("MethodParams", params.getClass().getSimpleName());
        assertEquals("tmp.schema.json", params.getClass().getMethod("getLocation").invoke(params));
    }

    @ParameterizedTest
    @ValueSource(strings = {"orderId: ~", "orderId: null"})
    void otherAttributesNullValue(String entry) {
        assertNullValueRejected(compileNullValueSources(), """
                demo:
                  properties:
                    %s
                """.formatted(entry), "$.demo.properties", "orderId");
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "flag", "count"})
    void attributeNullValue(String attribute) {
        assertNullValueRejected(compileNullValueSources(), """
                demo:
                  %s: ~
                """.formatted(attribute), "$.demo", attribute);
    }

    private static void assertNullValueRejected(CompilerResult result, String yaml, String path, String key) {
        var e = assertThrows(RuntimeException.class, () -> parseYAML(result, yaml));
        var c = assertInstanceOf(ConfigurationParsingException.class, ExceptionUtil.getRootCause(e));
        assertEquals("Value of '%s' must not be null.".formatted(key), c.getMessage());
        var pc = c.getParsingContext();
        assertNotNull(pc);
        assertEquals(path, pc.getPath());
        assertEquals(key, pc.getKey());
    }

    private static CompilerResult compileNullValueSources() {
        var sources = splitSources(MC_MAIN_DEMO + """
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="demo", topLevel=true, component=false)
                public class DemoElement {
                    @MCAttribute
                    public void setName(String name) { }
                    @MCAttribute
                    public void setFlag(boolean flag) { }
                    @MCAttribute
                    public void setCount(int count) { }
                    @MCChildElement
                    public void setProperties(PropertiesElement properties) { }
                }
                ---
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                import java.util.Map;
                @MCElement(name="properties", component=false)
                public class PropertiesElement {
                    @MCOtherAttributes
                    public void setProperties(Map<String, String> properties) { }
                }
                """);
        var result = compile(sources, false);
        assertCompilerResult(true, result);
        return result;
    }

    private static CompilerResult compileMethodMapSources() {
        var sources = splitSources(MC_MAIN_DEMO + """
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                @MCElement(name="api", topLevel=true, component=false)
                public class ApiElement {
                    private MethodDefinitions methods;
                
                    @MCChildElement
                    public void setMethods(MethodDefinitions methods) { this.methods = methods; }
                    public MethodDefinitions getMethods() { return methods; }
                }
                ---
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                import java.util.LinkedHashMap;
                import java.util.Map;
                
                @MCElement(name="methods", component=false)
                public class MethodDefinitions {
                    private final Map<String, MethodElement> methods = new LinkedHashMap<>();
                
                    @MCOtherAttributes
                    public void setMethods(Map<String, MethodElement> methods) {
                        this.methods.putAll(methods);
                    }
                
                    public Map<String, MethodElement> getMethods() { return methods; }
                }
                ---
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                
                @MCElement(name="method", component=false)
                public class MethodElement {
                    private MethodParams params;
                
                    @MCChildElement
                    public void setParams(MethodParams params) { this.params = params; }
                    public MethodParams getParams() { return params; }
                }
                ---
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                
                @MCElement(name="params", component=false)
                public class GlobalParams {
                    @MCAttribute
                    public void setOther(String other) { }
                }
                ---
                package com.predic8.membrane.demo;
                import com.predic8.membrane.annot.*;
                
                @MCElement(name="params", component=false, id="method-params")
                public class MethodParams {
                    private String location;
                
                    @MCAttribute
                    public void setLocation(String location) { this.location = location; }
                    public String getLocation() { return location; }
                }
                """);
        var result = compile(sources, false);
        assertCompilerResult(true, result);
        return result;
    }

    private static @NotNull ConfigurationParsingException getCause(RuntimeException e) {
        return (ConfigurationParsingException) ExceptionUtil.getRootCause(e);
    }
}
