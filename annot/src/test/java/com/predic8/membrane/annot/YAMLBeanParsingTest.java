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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import com.networknt.schema.SchemaRegistry;
import com.predic8.membrane.annot.util.CompilerHelper;
import com.predic8.membrane.annot.util.CompilerResult;
import com.predic8.membrane.annot.beanregistry.BeanRegistry;
import com.predic8.membrane.annot.yaml.ConfigurationParsingException;
import com.predic8.membrane.annot.yaml.YamlSchemaValidationException;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.List;

import static com.networknt.schema.SpecificationVersion.DRAFT_2020_12;
import static com.predic8.membrane.annot.SpringConfigurationXSDGeneratingAnnotationProcessorTest.MC_MAIN_DEMO;
import static com.predic8.membrane.annot.util.CompilerHelper.*;
import static org.junit.jupiter.api.Assertions.*;

public class YAMLBeanParsingTest {

    @Test
    void beanComponentIsInstantiatedAndInjectedViaRefInList() {
        BeanRegistry r = parse("""
            components:
              dep:
                bean:
                  class: com.predic8.membrane.demo.Dep
              myBean:
                bean:
                  class: com.predic8.membrane.demo.MyBean
                  scope: singleton
                  constructorArgs:
                    - { value: "8080" }
                    - { ref: "#/components/dep" }
                  properties:
                    - { name: "name", value: "abc" }
                    - { name: "l", value: "7" }
                    - { name: "d", value: "1.5" }
            ---
            holder:
              items:
                - $ref: "#/components/myBean"
            """);

        Object holder = firstBeanBySimpleName(r, "HolderElement");
        @SuppressWarnings("unchecked")
        List<Object> items = (List<Object>) call(holder, "getItems");

        assertEquals(1, items.size());
        Object myBean = items.getFirst();

        assertEquals("MyBean", myBean.getClass().getSimpleName());
        assertEquals(8080, ((Number) call(myBean, "getPort")).intValue());
        assertEquals("abc", call(myBean, "getName"));
        assertEquals(7L, ((Number) call(myBean, "getL")).longValue());
        assertEquals(1.5d, ((Number) call(myBean, "getD")).doubleValue());
        assertNotNull(call(myBean, "getDep"));
        assertEquals("Dep", call(myBean, "getDep").getClass().getSimpleName());
    }

    @Test
    void spelIsEvaluatedInBeanPropertiesAndConstructorArgs() {
        final var r = parse("""
            components:
              dep:
                bean:
                  class: com.predic8.membrane.demo.Dep
              myBean:
                bean:
                  class: com.predic8.membrane.demo.MyBean
                  constructorArgs:
                    - { value: "#{env.MEMBRANE_SPEL_TEST ?: '8080'}" }
                    - { ref: "#/components/dep" }
                  properties:
                    - { name: "name", value: "prefix-#{env.MEMBRANE_SPEL_TEST ?: 'X'}-suffix" }
                    - { name: "l", value: "#{env.MEMBRANE_SPEL_TEST ?: '7'}" }
            """);

        final var myBean = r.resolve("#/components/myBean");
        assertEquals(8080, ((Number) call(myBean, "getPort")).intValue());
        assertEquals("prefix-X-suffix", call(myBean, "getName"));
        assertEquals(7L, ((Number) call(myBean, "getL")).longValue());
    }

    @Test
    void invalidSpelInConstructorArgIsReported() {
        final var ex = assertThrows(ConfigurationParsingException.class, () -> parse("""
            components:
              dep:
                bean:
                  class: com.predic8.membrane.demo.Dep
              myBean:
                bean:
                  class: com.predic8.membrane.demo.MyBean
                  constructorArgs:
                    - { value: "#{1 +}" }
                    - { ref: "#/components/dep" }
            """));
        assertAnyErrorContains(ex, "Bean com.predic8.membrane.demo.MyBean, constructor argument 1:", "Invalid SpEL expression");
    }

    @Test
    void invalidSpelInPropertyNamesTheProperty() {
        final var ex = assertThrows(ConfigurationParsingException.class, () -> parse("""
            components:
              r:
                bean:
                  class: com.predic8.membrane.demo.WithFields
                  properties:
                    - { name: "name", value: "#{1 +}" }
            """));
        assertAnyErrorContains(ex, "Bean com.predic8.membrane.demo.WithFields, property 'name':", "Invalid SpEL expression");
    }

    @Test
    void spelIsEvaluatedForFieldsWithoutSetter() {
        final var bean = parse("""
            components:
              r:
                bean:
                  class: com.predic8.membrane.demo.WithFields
                  properties:
                    - { name: "name", value: "#{'a' + 'b'}" }
                    - { name: "port", value: "#{'80' + '80'}" }
            """).resolve("#/components/r");
        assertEquals("ab", call(bean, "getName"));
        assertEquals(8080, call(bean, "getPort"));
    }

    @Test
    void failedFieldConversionDoesNotExposeEvaluatedValue() {
        final var ex = assertThrows(RuntimeException.class, () -> parse("""
            components:
              r:
                bean:
                  class: com.predic8.membrane.demo.WithFields
                  properties:
                    - { name: "port", value: "#{'s3c' + 'r3t'}" }
            """));
        assertAnyErrorContains(ex, "property 'port'", "#{'s3c' + 'r3t'}");
        assertNotInExceptionChain(ex, "s3cr3t");
    }

    @Test
    void invalidSpelIsReportedEvenIfAnEarlierConstructorArgDoesNotConvert() {
        final var ex = assertThrows(ConfigurationParsingException.class, () -> parse("""
            components:
              myBean:
                bean:
                  class: com.predic8.membrane.demo.MyBean
                  constructorArgs:
                    - { value: "abc" }
                    - { value: "#{1 +}" }
            """));
        assertAnyErrorContains(ex, "constructor argument 2:", "Invalid SpEL expression");
    }

    @Test
    void failedEvaluationDoesNotExposeEvaluatedValue() {
        final var ex = assertThrows(ConfigurationParsingException.class, () -> parse("""
            components:
              r:
                bean:
                  class: com.predic8.membrane.demo.WithFields
                  properties:
                    - { name: "name", value: "#{'x' matches 's3c' + 'r3t['}" }
            """));
        assertAnyErrorContains(ex, "Bean com.predic8.membrane.demo.WithFields, property 'name':", "#{'x' matches 's3c' + 'r3t['}");
        assertNotInExceptionChain(ex, "s3cr3t");
    }

    @Test
    void failedConversionDoesNotExposeEvaluatedValue() {
        final var ex = assertThrows(RuntimeException.class, () -> parse("""
            components:
              dep:
                bean:
                  class: com.predic8.membrane.demo.Dep
              myBean:
                bean:
                  class: com.predic8.membrane.demo.MyBean
                  constructorArgs:
                    - { value: 8080 }
                    - { ref: "#/components/dep" }
                  properties:
                    - { name: "l", value: "#{'s3c' + 'r3t'}" }
            """));
        assertAnyErrorContains(ex, "property 'l'", "#{'s3c' + 'r3t'}");
        assertNotInExceptionChain(ex, "s3cr3t");
    }

    @Test
    void setterRejectingEvaluatedValueDoesNotExposeIt() {
        final var ex = assertThrows(RuntimeException.class, () -> parse("""
            components:
              r:
                bean:
                  class: com.predic8.membrane.demo.Rejecting
                  properties:
                    - { name: "value", value: "#{'s3c' + 'r3t'}" }
            """));
        assertAnyErrorContains(ex, "property 'value'", "#{'s3c' + 'r3t'}");
        assertNotInExceptionChain(ex, "s3cr3t");
    }

    @Test
    void constructorRejectingEvaluatedValueDoesNotExposeIt() {
        final var ex = assertThrows(RuntimeException.class, () -> parse("""
            components:
              r:
                bean:
                  class: com.predic8.membrane.demo.Rejecting
                  constructorArgs:
                    - { value: "#{'s3c' + 'r3t'}" }
            """));
        assertAnyErrorContains(ex, "Rejecting rejected its arguments");
        assertNotInExceptionChain(ex, "s3cr3t");
    }

    @Test
    void setterRejectingLiteralValueKeepsItsCause() {
        final var ex = assertThrows(RuntimeException.class, () -> parse("""
            components:
              r:
                bean:
                  class: com.predic8.membrane.demo.Rejecting
                  properties:
                    - { name: "value", value: "plain" }
            """));
        assertAnyErrorContains(ex, "bad value: plain");
    }

    @Test
    void unquotedScalarsAreAcceptedInBeanPropertiesAndConstructorArgs() throws IOException {
        final var yaml = """
            components:
              dep:
                bean:
                  class: com.predic8.membrane.demo.Dep
              myBean:
                bean:
                  class: com.predic8.membrane.demo.MyBean
                  constructorArgs:
                    - { value: 8080 }
                    - { ref: "#/components/dep" }
                  properties:
                    - { name: "l", value: 7 }
                    - { name: "d", value: 1.5 }
            """;
        final var result = compileBeanDemo();
        assertSchemaValid(result, yaml);

        final var myBean = parseYAML(result, yaml).resolve("#/components/myBean");
        assertEquals(8080, ((Number) call(myBean, "getPort")).intValue());
        assertEquals(7L, ((Number) call(myBean, "getL")).longValue());
        assertEquals(1.5d, ((Number) call(myBean, "getD")).doubleValue());
    }

    @Test
    void singletonResolveReference() {
        BeanRegistry r = parse("""
            components:
              s:
                bean:
                  class: com.predic8.membrane.demo.Counting
                  scope: singleton
            """);

        Object s1 = r.resolve("#/components/s");
        Object s2 = r.resolve("#/components/s");
        assertSame(s1, s2, "singleton must return same instance");
        assertEquals(call(s1, "getId"), call(s2, "getId"));
    }

    @Test
    void prototypeResolveReference() {
        BeanRegistry r = parse("""
            components:
              p:
                bean:
                  class: com.predic8.membrane.demo.Counting
                  scope: prototype
            """);

        Object p1 = r.resolve("#/components/p");
        Object p2 = r.resolve("#/components/p");
        assertNotSame(p1, p2, "prototype must return new instance");
        assertNotEquals(call(p1, "getId"), call(p2, "getId"));
    }

    @Test
    void missingClassFailsFastOnResolve() {
        var ex = assertThrows(RuntimeException.class, () -> {
            parse("""
            components:
              x:
                bean:
                  scope: singleton
            """);
        });
        assertAnyErrorContains(ex, "Missing/blank 'class' in bean spec.");
    }

    @Disabled // Not detected by YAML parser
    @Test
    void unknownBeanPropertyIsSchemaError() {
        var ex = assertThrows(RuntimeException.class, () -> parse("""
            components:
              x:
                bean:
                  class: com.predic8.membrane.demo.Dep
                  doesNotExist: 1
            """));
        assertSchemaErrorContains(ex, "doesNotExist", "is not defined in the schema and the schema does not allow additional properties");
    }


    private BeanRegistry parse(String yaml) {
        return parseYAML(compileBeanDemo(), yaml);
    }

    private static CompilerResult compileBeanDemo() {
        var sources = splitSources(MC_MAIN_DEMO + BEAN_DEMO_SOURCES);
        var result = CompilerHelper.compile(sources, false);
        assertCompilerResult(true, result);
        return result;
    }

    private static void assertSchemaValid(CompilerResult result, String yaml) throws IOException {
        try (var is = result.classLoader().getResourceAsStream("com/predic8/membrane/demo/config/json/membrane.schema.json")) {
            assertNotNull(is, "membrane.schema.json was not generated");
            final var errors = SchemaRegistry.withDefaultDialect(DRAFT_2020_12)
                    .getSchema(new ObjectMapper().readTree(is))
                    .validate(new YAMLMapper().readTree(yaml));
            assertTrue(errors.isEmpty(), () -> "Expected YAML to match the schema, but got " + errors);
        }
    }

    private static Object firstBeanBySimpleName(BeanRegistry r, String simpleName) {
        return r.getBeans().stream()
                .filter(b -> b != null && b.getClass().getSimpleName().equals(simpleName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Bean not found: " + simpleName));
    }

    private static Object call(Object target, String method) {
        try {
            Method m = target.getClass().getMethod(method);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void assertSchemaErrorContains(RuntimeException ex, String... needles) {
        var root = getRootCause(ex);
        if (!(root instanceof YamlSchemaValidationException yse))
            throw new AssertionError("Expected YamlSchemaValidationException but got: " + root, root);

        assertFalse(yse.getErrors().isEmpty(), "Expected schema errors.");

        for (var n : needles) {
            boolean found = yse.getErrors().stream().anyMatch(err -> {
                String msg = err.getMessage();
                String s1 = msg != null ? msg : "";
                String s2 = err.toString();
                return s1.contains(n) || s2.contains(n);
            });
            assertTrue(found, () -> "Expected schema error to contain '" + n + "' but was: " + yse.getErrors());
        }
    }

    private void assertAnyErrorContains(RuntimeException ex, String... needles) {
        var root = getRootCause(ex);
        var msg = root.getMessage() != null ? root.getMessage() : root.toString();
        for (var n : needles)
            assertTrue(msg.toLowerCase().contains(n.toLowerCase()),
                    () -> "Expected error to contain '" + n + "' but was: " + msg);
    }

    private static void assertNotInExceptionChain(Throwable ex, String text) {
        for (Throwable t = ex; t != null; t = t.getCause())
            assertFalse(String.valueOf(t.getMessage()).contains(text), () -> "'%s' exposed in: %s".formatted(text, ex));
    }

    private Throwable getRootCause(Throwable e) {
        return (e.getCause() == null) ? e : getRootCause(e.getCause());
    }

    private static final String BEAN_DEMO_SOURCES = """
        ---
        package com.predic8.membrane.demo;
        import com.predic8.membrane.annot.*;
        import java.util.List;

        @MCElement(name="holder", topLevel=true, component=false)
        public class HolderElement {
            private List<Object> items;

            public List<Object> getItems() { return items; }

            @MCChildElement
            public void setItems(List<Object> items) { this.items = items; }
        }
        ---
        package com.predic8.membrane.demo;
        public class Dep {}
        ---
        package com.predic8.membrane.demo;

        public class MyBean {
            private final int port;
            private final Dep dep;
            private String name;
            private long l;
            public double d;

            public MyBean(int port, Dep dep) {
                this.port = port;
                this.dep = dep;
            }

            public int getPort() { return port; }
            public Dep getDep() { return dep; }

            public String getName() { return name; }
            public void setName(String name) { this.name = name; }

            public long getL() { return l; }
            private void setL(long l) { this.l = l; }

            public double getD() { return d; }
        }
        ---
        package com.predic8.membrane.demo;

        public class WithFields {
            private int port;
            private String name;
            public int getPort() { return port; }
            public String getName() { return name; }
        }
        ---
        package com.predic8.membrane.demo;

        public class Rejecting {
            public Rejecting() {}
            public Rejecting(String value) { throw new IllegalArgumentException("bad value: " + value); }
            public void setValue(String value) { throw new IllegalArgumentException("bad value: " + value); }
        }
        ---
        package com.predic8.membrane.demo;

        import java.util.concurrent.atomic.AtomicInteger;

        public class Counting {
            private static final AtomicInteger C = new AtomicInteger();
            private final int id = C.incrementAndGet();
            public int getId() { return id; }
        }
        ---
        package com.predic8.membrane.demo;
        import com.predic8.membrane.annot.*;
        @MCElement(name="child")
        public class Child2Element {
        }
        """;
}
