/* Copyright 2009, 2021 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.annot.generator;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.predic8.membrane.annot.ProcessingException;
import com.predic8.membrane.annot.generator.kubernetes.AbstractGrammar;
import com.predic8.membrane.annot.generator.kubernetes.model.*;
import com.predic8.membrane.annot.model.*;
import com.predic8.membrane.annot.model.doc.Doc;
import org.jetbrains.annotations.NotNull;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.tools.FileObject;
import java.io.BufferedWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.predic8.membrane.annot.Constants.JSON_SCHEMA_VERSION;
import static com.predic8.membrane.annot.generator.kubernetes.model.SchemaFactory.*;
import static com.predic8.membrane.annot.generator.util.SchemaGeneratorUtil.escapeJsonContent;
import static com.predic8.membrane.annot.model.OtherAttributesInfo.ValueType.STRING;
import static java.util.Locale.ROOT;
import static javax.lang.model.element.ElementKind.ENUM;
import static javax.lang.model.element.ElementKind.ENUM_CONSTANT;
import static javax.lang.model.element.Modifier.ABSTRACT;
import static javax.tools.StandardLocation.CLASS_OUTPUT;

/**
 * TODOs:
 * - ports are strings
 * - Choose/cases/case has one nesting to much
 * - apiKey/extractors/expressionExtractor/expression => too much?
 */
public class JsonSchemaGenerator extends AbstractGrammar {

    public static final String MEMBRANE_SCHEMA_JSON_FILENAME = "membrane.schema.json";
    public static final String COMPONENTS = "components";
    private static final String INTERCEPTOR_FQN = "com.predic8.membrane.core.interceptor.Interceptor";
    private static final String JSON_SCHEMA_DEFS_PREFIX = "#/$defs/";
    private static final String $_REF = "$ref";
    private static final String FLOW_PARSER_DEF_NAME = "flowParser";

    // TODO keep this pattern or allow *?
    public static final String COMPONENT_ID_PATTERN = "^[A-Za-z_][A-Za-z0-9_-]*$";

    private final Map<String, String> noEnvelopeParserSourceByDefName = new HashMap<>();

    private boolean flowDefCreated = false;
    private Schema schema;

    public JsonSchemaGenerator(ProcessingEnvironment processingEnv) {
        super(processingEnv);
    }

    public void write(Model m) throws IOException {
        for (MainInfo main : m.getMains()) {
            assemble(m, main);
        }
    }

    private void assemble(Model m, MainInfo main) throws IOException {
        // Reset so multiple calls would be possible
        flowDefCreated = false;
        schema = schema("membrane").version(JSON_SCHEMA_VERSION);
        noEnvelopeParserSourceByDefName.clear();

        addParserDefinitions(m, main);
        addTopLevelProperties(m, main);

        writeSchema(main, schema);
    }

    private void addTopLevelProperties(Model m, MainInfo main) {
        schema.additionalProperties(false);

        var top = main.getElements().values().stream()
                .filter(e -> e.getAnnotation().topLevel())
                .toList();

        for (ElementInfo e : top) {
            String name = e.getAnnotation().name();
            schema.property(defsSchemaRef(name, e.getXSDTypeName(m)));
        }

        if (!top.isEmpty()) {
            schema.minProperties(1).maxProperties(1);
        }
    }

    private void addParserDefinitions(Model m, MainInfo main) {
        for (ElementInfo elementInfo : main.getElements().values()) {

            if (elementInfo.getAnnotation().mixed() && !getJsonVisibleChildElementSpecs(elementInfo).isEmpty()) {
                throw new ProcessingException(
                        "@MCElement(..., mixed=true) and @MCTextContent is not compatible with @MCChildElement.",
                        elementInfo.getElement()
                );
            }

            schema.definition(createParser(m, main, elementInfo));
        }
    }

    private AbstractSchema<?> createParser(Model model, MainInfo main, ElementInfo elementInfo) {
        String parserName = elementInfo.getXSDTypeName(model);

        AbstractSchema<?> parser;
        if (isComponentsMap(elementInfo)) {
            parser = createComponentsMapParser(model, main, elementInfo, parserName);
        } else if (elementInfo.getAnnotation().noEnvelope()) {
            parser = createNoEnvelopeParser(model, main, elementInfo, parserName);
        } else if (elementInfo.getAnnotation().collapsed()) {
            // enforce the inline form for collapsed elements
            parser = createCollapsedParser(elementInfo, parserName);
        } else {
            parser = createRegularParser(model, main, elementInfo, parserName);
        }

        return parser;
    }

    private AbstractSchema<?> createNoEnvelopeParser(Model model, MainInfo main, ElementInfo elementInfo, String parserName) {
        // With noEnvelope=true, there should be exactly one child element
        List<ChildElementInfo> visibleChildElementSpecs = getJsonVisibleChildElementSpecs(elementInfo);
        if (visibleChildElementSpecs.isEmpty()) {
            throw new ProcessingException(
                    "@MCElement(noEnvelope=true) must declare at least one JSON-visible @MCChildElement.",
                    elementInfo.getElement()
            );
        }
        ChildElementInfo childSpec = visibleChildElementSpecs.getFirst();
        String childName = childSpec.getPropertyName();

        boolean flowParserType = shouldGenerateFlowParserType(childSpec);
        if (flowParserType) {
            ensureFlowParserDefinition(getFlowItemSchema(model, main, childSpec));
            return ref(parserName).ref(defsRefPath(FLOW_PARSER_DEF_NAME));
        }

        String defName = childName + "Parser";
        String sourceType = childSpec.getTypeDeclaration() == null ? "<null>" : childSpec.getTypeDeclaration().getQualifiedName().toString();

        String previousSourceType = noEnvelopeParserSourceByDefName.putIfAbsent(defName, sourceType);
        if (previousSourceType != null && !previousSourceType.equals(sourceType)) {
            throw new ProcessingException(
                    "Conflicting noEnvelope parser definition '%s': %s vs %s"
                            .formatted(defName, previousSourceType, sourceType),
                    childSpec.getE()
            );
        }

        if (previousSourceType == null) {
            SchemaArray childParserArray = array(defName);
            processMCChilds(model, main, childSpec.getEi(), childParserArray);
            schema.definition(childParserArray);
        }

        return ref(parserName).ref(defsRefPath(childName + "Parser"));
    }

    private AbstractSchema<?> createCollapsedParser(ElementInfo elementInfo, String parserName) {
        if (elementInfo.getAnnotation().noEnvelope()) {
            throw new ProcessingException(
                    "@MCElement(collapsed=true) is not compatible with noEnvelope=true.",
                    elementInfo.getElement()
            );
        }
        return createCollapsedInlineParser(elementInfo, parserName);
    }

    private AbstractSchema<?> createRegularParser(Model model, MainInfo main, ElementInfo elementInfo, String parserName) {
        SchemaObject parserSchema = getParserSchemaObject(elementInfo, parserName);

        collectProperties(model, main, elementInfo, parserSchema);

        // Allow object-level component reference if any setter expects a component.
        if (hasComponentChild(elementInfo, main) && !parserSchema.hasProperty($_REF)) {
            parserSchema.property(string($_REF)
                    .description("JSON Pointer to a component.")
                    .required(false));
        }

        addRequiredChildren(main, elementInfo, parserSchema);

        return parserSchema;
    }

    private AbstractSchema<?> createCollapsedInlineParser(ElementInfo ei, String parserName) {
        var attrs = ei.getAis().stream().toList();

        boolean hasText = ei.getTci() != null;
        boolean hasChildren = !getJsonVisibleChildElementSpecs(ei).isEmpty();

        if (hasChildren) {
            throw new ProcessingException("@MCElement(collapsed=true) must not declare child elements.", ei.getElement());
        }
        if (hasText && !attrs.isEmpty()) {
            throw new ProcessingException("@MCElement(collapsed=true) must not mix @MCTextContent with @MCAttribute.", ei.getElement());
        }

        // collapsed via single @MCTextContent -> scalar string
        if (hasText) {
            return SchemaFactory.from("string")
                    .name(parserName)
                    .type("string")
                    .description(getDescriptionContent(ei));
        }

        // collapsed via a single @MCAttribute-> scalar of that attribute type
        if (attrs.size() == 1) {
            AttributeInfo ai = attrs.getFirst();
            String type = ai.getSchemaType(processingEnv.getTypeUtils());

            AbstractSchema<?> s = SchemaFactory.from(type)
                    .name(parserName)
                    .typeAllowingString(type)
                    .description(getDescriptionContent(ai).isEmpty() ? getDescriptionContent(ei) : getDescriptionContent(ai));

            if (ai.isEnum(processingEnv.getTypeUtils()) && !"boolean".equals(type)) {
                s.enumValues(ai.enumsAsLowerCaseList(processingEnv.getTypeUtils()));
            }
            return s;
        }

        throw new ProcessingException(
                "@MCElement(collapsed=true) requires exactly one @MCAttribute or exactly one @MCTextContent.",
                ei.getElement()
        );
    }


    private SchemaObject getParserSchemaObject(ElementInfo elementInfo, String parserName) {
        return object(parserName)
                .additionalProperties(false)
                .description(getDescriptionContent(elementInfo));
    }

    private boolean isComponentsMap(ElementInfo ei) {
        return COMPONENTS.equals(ei.getAnnotation().name()) && ei.isObject();
    }

    private String getDescriptionContent(AbstractJavadocedInfo elementInfo) {
        Doc doc = elementInfo.getDoc(processingEnv);
        if (doc == null) {
            return "";
        }
        return doc.getEntries().stream()
                .filter(e -> "description".equals(e.getKey()))
                .map(e -> e.getValueAsXMLSnippet(false))
                .findFirst().orElse("");
    }

    private FileObject createFile(MainInfo main) throws IOException {
        List<Element> sources = new ArrayList<>(main.getInterceptorElements());
        sources.add(main.getElement());
        return processingEnv.getFiler()
                .createResource(
                        CLASS_OUTPUT,
                        getOutputPackage(main),
                        MEMBRANE_SCHEMA_JSON_FILENAME,
                        sources.toArray(new Element[0])
                );
    }

    private static @NotNull String getOutputPackage(MainInfo main) {
        return main.getAnnotation().outputPackage().replaceAll("\\.spring$", ".json");
    }

    private void processMCAttributes(MainInfo main, ElementInfo i, SchemaObject so) {
        i.getAis().forEach(ai -> {

            // skip attributes marked with @MCExcludeFromSchema
            if (ai.excludedFromJsonSchema())
                return;

            final var property = createProperty(ai);
            // BeanFactory converts bean values itself, so unquoted scalars like value: 8080 are valid
            if (isBeanValue(main, i, ai))
                property.types("string", "number", "boolean");
            so.property(property);
        });
    }

    private static boolean isBeanValue(MainInfo main, ElementInfo i, AttributeInfo ai) {
        return "value".equals(ai.getXMLName())
               && i.getElement().getEnclosingElement() instanceof TypeElement outer
               && outer.getQualifiedName().contentEquals(main.getAnnotation().outputPackage() + "." + BeanClassGenerator.CLASS_NAME);
    }

    private AbstractSchema<?> createProperty(AttributeInfo ai) {
        String type = ai.getSchemaType(processingEnv.getTypeUtils());
        AbstractSchema<?> s = SchemaFactory.from(type)
                .name(ai.getXMLName())
                .description(getDescriptionContent(ai))
                .typeAllowingString(type)
                .required(ai.isRequired());
        // Add enum values if the type is an enum. If it is an enum for a boolean value, rely on the "boolean" type.
        if (ai.isEnum(processingEnv.getTypeUtils()) && !"boolean".equals(type)) {
            s.enumValues(ai.enumsAsLowerCaseList(processingEnv.getTypeUtils()));
        }
        return s;
    }


    private void collectProperties(Model model, MainInfo main, ElementInfo elementInfo, SchemaObject parserSchema) {
        processMCAttributes(main, elementInfo, parserSchema);
        collectTextContent(elementInfo, parserSchema);
        processMCChilds(model, main, elementInfo, parserSchema);
        processMCOtherAttributes(model, main, elementInfo, parserSchema);
    }

    private void processMCOtherAttributes(Model model, MainInfo main, ElementInfo elementInfo, SchemaObject parserSchema) {
        var otherAttributes = elementInfo.getOai();
        if (otherAttributes == null) {
            return;
        }

        if (otherAttributes.getValueType() == STRING) {
            // The YAML parser converts numbers and booleans to strings, e.g. callTimeout: 30000
            parserSchema.additionalProperties(basic(null).types("string", "number", "boolean"));
            return;
        }

        var valueElementInfo = main.getElements().get(otherAttributes.getMapValueType());
        if (valueElementInfo == null) {
            parserSchema.additionalProperties(true);
            return;
        }

        parserSchema.additionalProperties(
                ref("additionalProperties").ref(defsRefPath(valueElementInfo.getXSDTypeName(model)))
        );
    }

    private void collectTextContent(ElementInfo elementInfo, SchemaObject parserSchema) {
        if (elementInfo.getTci() == null)
            return;

        var textProperty = string(elementInfo.getTci().getPropertyName());
        // textProperty.addAttribute("description", getDescriptionAsText(elementInfo));
        // textProperty.addAttribute("x-intellij-html-description", getDescriptionAsHtml(elementInfo));
        parserSchema.property(textProperty);
    }

    private void processMCChilds(Model model, MainInfo main, ElementInfo parentElementInfo, AbstractSchema<?> parentSchema) {
        for (ChildElementInfo childSpec : getJsonVisibleChildElementSpecs(parentElementInfo)) {

            if (!childSpec.isList()) {
                if (parentSchema instanceof SchemaObject parentObjectSchema) {
                    addChildsAsProperties(model, main, childSpec, parentObjectSchema, isComponentsList(parentElementInfo, childSpec), false);
                }
                continue;
            }

            if (isScalarChildList(childSpec)) {
                attachArrayItems(parentElementInfo, parentSchema, childSpec, scalarItemsSchema(childSpec));
                continue;
            }

            if (shouldGenerateFlowParserType(childSpec)) {
                processList(parentElementInfo, parentSchema, childSpec, getFlowItemSchema(model, main, childSpec));
                continue;
            }

            if (shouldInlineListItems(main, childSpec)) {
                processInlineList(model, main, parentElementInfo, parentSchema, childSpec);
                continue;
            }

            AbstractSchema<?> listItemObjectSchema = processList(parentElementInfo, parentSchema, childSpec, null);
            addChildsAsProperties(model, main, childSpec, (SchemaObject) listItemObjectSchema, isComponentsList(parentElementInfo, childSpec), true);
        }
    }

    private void processInlineList(Model model, MainInfo main, ElementInfo parentElementInfo, AbstractSchema<?> parentSchema, ChildElementInfo childSpec) {
        var childDeclaration = requireChildElementDeclarationInfo(main, childSpec);

        ElementInfo itemElementInfo = childDeclaration.getElementInfo().stream()
                .filter(candidateElementInfo -> !candidateElementInfo.getAnnotation().topLevel())
                .findFirst()
                .orElseThrow(); // should never happen due to shouldInlineListItems

        AbstractSchema<?> itemsSchema = defsSchemaRef(itemElementInfo.getAnnotation().name(), itemElementInfo.getXSDTypeName(model));

        // keep "- $ref: ..." alternative for component items
        if (!isComponentsList(parentElementInfo, childSpec) && itemElementInfo.getAnnotation().component()) {
            var variants = new ArrayList<AbstractSchema<?>>();
            variants.add(itemsSchema);
            variants.add(componentRefVariantSchema(true));
            itemsSchema = anyOf(variants);
        }

        attachArrayItems(parentElementInfo, parentSchema, childSpec, itemsSchema);
    }

    private static @NotNull SchemaObject getFlowItemSchema(Model model, MainInfo main, ChildElementInfo childSpec) {
        var flowItem = object()
                .additionalProperties(false)
                .minProperties(1)
                .maxProperties(1);

        for (ElementInfo candidateElementInfo : requireChildElementDeclarationInfo(main, childSpec).getElementInfo()) {
            if (candidateElementInfo.getAnnotation().excludeFromFlow())
                continue;

            flowItem.property(defsSchemaRef(candidateElementInfo.getAnnotation().name(), candidateElementInfo.getXSDTypeName(model)));
        }

        // Allow referencing a component instance directly on list-item level:
        // flow:
        //   - $ref: ...
        flowItem.property(string($_REF));
        return flowItem;
    }

    private static ChildElementDeclarationInfo requireChildElementDeclarationInfo(MainInfo main, ChildElementInfo childSpec) {
        ChildElementDeclarationInfo decl = getChildElementDeclarationInfo(main, childSpec);
        if (decl != null) {
            return decl;
        }
        throw new ProcessingException(
                "Missing child element declaration for child property '%s' (type: %s)."
                        .formatted(childSpec.getPropertyName(), childSpec.getTypeDeclaration() == null
                                ? "<null>"
                                : childSpec.getTypeDeclaration().getQualifiedName().toString()),
                childSpec.getE()
        );
    }

    private boolean isScalarChildList(ChildElementInfo childSpec) {
        return childSpec.isList() && getScalarSchemaKind(childSpec) != ScalarSchemaKind.NONE;
    }

    private AbstractSchema<?> scalarItemsSchema(ChildElementInfo childSpec) {
        if (childSpec.getTypeDeclaration().getKind() == ENUM) {
            // Suggest the constants, but allow other spellings and expressions like a single enum value does.
            return anyOf(List.of(new SchemaString(null).enumeration(getEnumConstants(childSpec)), new SchemaString(null)));
        }
        return switch (getScalarSchemaKind(childSpec)) {
            case STRING, NONE -> SchemaFactory.from("string").type("string");
            case BOOLEAN -> SchemaFactory.from("boolean").type("boolean");
            case INTEGER -> SchemaFactory.from("integer").type("integer");
            case NUMBER -> SchemaFactory.from("number").type("number");
        };
    }

    private static @NotNull List<String> getEnumConstants(ChildElementInfo childSpec) {
        return childSpec.getTypeDeclaration().getEnclosedElements().stream()
                .filter(e -> e.getKind() == ENUM_CONSTANT)
                .map(e -> e.getSimpleName().toString().toLowerCase(ROOT))
                .toList();
    }

    private boolean isComponentsList(ElementInfo parentElementInfo, ChildElementInfo childSpec) {
        return COMPONENTS.equals(parentElementInfo.getAnnotation().name())
                && parentElementInfo.getAnnotation().noEnvelope()
                && COMPONENTS.equals(childSpec.getPropertyName());
    }

    private boolean shouldGenerateFlowParserType(ChildElementInfo cei) {
        if (!cei.isList()) return false;
        if (isFlowFromWebSocket(cei)) return false;

        TypeElement interceptor = processingEnv.getElementUtils().getTypeElement(INTERCEPTOR_FQN);
        if (interceptor == null) {
            return INTERCEPTOR_FQN.equals(cei.getTypeDeclaration().getQualifiedName().toString());
        }
        return processingEnv.getTypeUtils().isAssignable(cei.getTypeDeclaration().asType(), interceptor.asType());
    }

    boolean isFlowFromWebSocket(ChildElementInfo cei) {
        // String had to be used cause for class we need dependency to core that is otherwise not needed.
        return "com.predic8.membrane.core.transport.ws.WebSocketInterceptorInterface".equals(cei.getTypeDeclaration().getQualifiedName().toString());
    }

    private AbstractSchema<?> processList(ElementInfo parentElementInfo, AbstractSchema<?> parentSchema, ChildElementInfo childSpec, AbstractSchema<?> flowItemSchema) {
        SchemaObject itemsObjectSchema = object("items");

        if (shouldGenerateFlowParserType(childSpec)) {
            addFlowParserRef(parentSchema, childSpec.getPropertyName(), flowItemSchema);
            return itemsObjectSchema;
        }

        itemsObjectSchema.type("object").additionalProperties(childSpec.getAnnotation().allowForeign());
        // The parser binds "{}" to a concrete item type but cannot pick an implementation for an abstract one.
        if (isAbstractOrInterface(childSpec.getTypeDeclaration()))
            itemsObjectSchema.minProperties(1);

        if (parentElementInfo.getAnnotation().noEnvelope()) {
            setItemsIfArray(parentSchema, itemsObjectSchema);
            return itemsObjectSchema;
        }
        addPropertyIfObject(parentSchema, createFromChild(childSpec, itemsObjectSchema));
        return itemsObjectSchema;
    }

    private void addFlowParserRef(AbstractSchema<?> parentSchema, String propertyName, AbstractSchema<?> flowItemSchema) {
        ensureFlowParserDefinition(flowItemSchema);
        SchemaRef flowParserRef = ref(propertyName).ref(defsRefPath(FLOW_PARSER_DEF_NAME));
        setItemsIfArray(parentSchema, flowParserRef);
        addPropertyIfObject(parentSchema, flowParserRef);
    }

    private void addChildsAsProperties(Model model, MainInfo main, ChildElementInfo childSpec, SchemaObject parentObjectSchema, boolean componentsContext, boolean listItemContext) {
        var childElementInfos = getChildElementInfos(main, childSpec);

        // Generic list-item reference support:
        // If this list can contain at least one @MCElement(component=true) type,
        // allow "- $ref: ..." as an alternative list item shape.
        if (listItemContext && !componentsContext && childElementInfos.stream().anyMatch(candidateElementInfo -> candidateElementInfo.getAnnotation().component())) {
            parentObjectSchema.property(string($_REF).required(false));
        }

        for (ElementInfo childElementInfo : childElementInfos) {
            parentObjectSchema.property(getRef(model, childElementInfo)
                    .description(getDescriptionContent(childElementInfo)));
        }
    }

    private static List<ElementInfo> getChildElementInfos(MainInfo main, ChildElementInfo childSpec) {
        return requireChildElementDeclarationInfo(main, childSpec).getElementInfo().stream()
                .filter(candidateElementInfo -> !candidateElementInfo.getAnnotation().topLevel())
                .toList();
    }

    // The schema cannot resolve a "$ref" to see which child it fills, so a "$ref" satisfies every required child.
    // The parser checks the rest at startup. Not as if/then: IntelliJ's completion then offers the required keys
    // in nested objects, too.
    private void addRequiredChildren(MainInfo main, ElementInfo elementInfo, SchemaObject parserSchema) {
        final var refAllowed = parserSchema.hasProperty($_REF);
        final var groups = new ArrayList<AbstractSchema<?>>();
        for (ChildElementInfo childSpec : getJsonVisibleChildElementSpecs(elementInfo)) {
            if (childSpec.isList() || !childSpec.isRequired())
                continue;

            final var keys = getChildElementInfos(main, childSpec).stream()
                    .map(childElementInfo -> childElementInfo.getAnnotation().name())
                    .toList();
            if (keys.isEmpty())
                continue;

            if (keys.size() == 1 && !refAllowed) {
                parserSchema.getProperty(keys.getFirst()).required(true);
                continue;
            }

            final var alternatives = new ArrayList<AbstractSchema<?>>();
            keys.forEach(key -> alternatives.add(requiredKey(key)));
            if (refAllowed)
                alternatives.add(requiredKey($_REF));
            groups.add(anyOf(alternatives));
        }
        if (!groups.isEmpty())
            parserSchema.allOf(groups);
    }

    private static SchemaRef getRef(Model model, ElementInfo elementInfo) {
        return defsSchemaRef(elementInfo.getAnnotation().name(), elementInfo.getXSDTypeName(model));
    }

    private static ChildElementDeclarationInfo getChildElementDeclarationInfo(MainInfo main, ChildElementInfo childSpec) {
        return getChildElementDeclarations(main).get(childSpec.getTypeDeclaration());
    }

    private static Map<TypeElement, ChildElementDeclarationInfo> getChildElementDeclarations(MainInfo main) {
        return main.getChildElementDeclarations();
    }

    private SchemaArray createFromChild(ChildElementInfo childSpec, SchemaObject itemsObjectSchema) {
        return array(childSpec.getPropertyName())
                .items(itemsObjectSchema)
                .required(childSpec.isRequired())
                .description(getDescriptionContent(childSpec));
    }

    @Override
    protected String fileName() {
        return "";
    }

    private void writeSchema(MainInfo main, Schema schema) throws IOException {
        try (BufferedWriter w = new BufferedWriter(createFile(main).openWriter())) {
            w.write(writer.writeValueAsString(schema.json(JsonNodeFactory.instance.objectNode())));
        }
    }

    private SchemaObject createComponentsMapParser(Model m, MainInfo main, ElementInfo elementInfo, String parserName) {
        SchemaObject parser = object(parserName)
                .additionalProperties(false) // only IDs via patternProperties
                .description(getDescriptionContent(elementInfo));
        parser.patternProperty(COMPONENT_ID_PATTERN, getComponentEntrySchema(m, main));
        return parser;
    }

    private static @NotNull SchemaObject getComponentEntrySchema(Model m, MainInfo main) {
        var entry = object()
                .additionalProperties(false)
                .minProperties(1)
                .maxProperties(1);

        for (ElementInfo comp : main.getElements().values()) {
            if (!comp.getAnnotation().component()) continue;
            if (comp.getAnnotation().topLevel()) continue;

            String n = comp.getAnnotation().name();
            entry.property(defsSchemaRef(n, comp.getXSDTypeName(m)));
        }
        return entry;
    }

    private boolean hasComponentChild(ElementInfo parentElementInfo, MainInfo main) {
        for (ChildElementInfo childSpec : getJsonVisibleChildElementSpecs(parentElementInfo)) {
            var childDeclaration = getChildElementDeclarationInfo(main, childSpec);
            if (childDeclaration == null) continue;

            if (childDeclaration.getElementInfo().stream().anyMatch(candidateElementInfo -> candidateElementInfo.getAnnotation().component()))
                return true;
        }
        return false;
    }

    private boolean shouldInlineListItems(MainInfo main, ChildElementInfo childSpec) {
        if (!childSpec.isList()) return false;
        if (childSpec.getAnnotation().allowForeign()) return false;

        var childDeclaration = getChildElementDeclarationInfo(main, childSpec);
        if (childDeclaration == null) return false;

        if (isAbstractOrInterface(childSpec.getTypeDeclaration())) return false;

        var candidateElementInfos = childDeclaration.getElementInfo().stream()
                .filter(candidateElementInfo -> !candidateElementInfo.getAnnotation().topLevel())
                .toList();

        // Only inline if there is exactly ONE possible list-item element type (no inheritance etc.)
        if (candidateElementInfos.size() != 1) return false;

        var itemElementInfo = candidateElementInfos.getFirst();

        if (itemElementInfo.getAnnotation().collapsed()) return false;
        if (itemElementInfo.getAnnotation().noEnvelope()) return false;

        return hasAnyConfigurableProperty(itemElementInfo, main);
    }

    private static boolean isAbstractOrInterface(TypeElement type) {
        return type.getKind().isInterface() || type.getModifiers().contains(ABSTRACT);
    }

    private void attachArrayItems(ElementInfo parentElementInfo, AbstractSchema<?> parentSchema, ChildElementInfo childSpec, AbstractSchema<?> arrayItemsSchema) {
        // noEnvelope list: parent is an array already
        if (parentElementInfo.getAnnotation().noEnvelope()) {
            setItemsIfArray(parentSchema, arrayItemsSchema);
            return;
        }
        addPropertyIfObject(parentSchema, array(childSpec.getPropertyName())
                .items(arrayItemsSchema)
                .required(childSpec.isRequired())
                .description(getDescriptionContent(childSpec)));
    }

    private boolean hasAnyConfigurableProperty(ElementInfo elementInfo, MainInfo main) {
        return elementInfo.getAis().stream()
                .filter(attributeInfo -> !attributeInfo.excludedFromJsonSchema())
                .anyMatch(attributeInfo -> !"id".equals(attributeInfo.getXMLName()))
                || elementInfo.getTci() != null
                || !getJsonVisibleChildElementSpecs(elementInfo).isEmpty()
                || elementInfo.getOai() != null
                || hasComponentChild(elementInfo, main);
    }

    private static List<ChildElementInfo> getJsonVisibleChildElementSpecs(ElementInfo elementInfo) {
        return elementInfo.getChildElementSpecs().stream()
                .filter(childElementInfo -> !childElementInfo.excludedFromJsonSchema())
                .toList();
    }

    private void setItemsIfArray(AbstractSchema<?> parentSchema, AbstractSchema<?> itemsSchema) {
        if (parentSchema instanceof SchemaArray schemaArray) {
            schemaArray.items(itemsSchema);
        }
    }

    private void addPropertyIfObject(AbstractSchema<?> parentSchema, AbstractSchema<?> propertySchema) {
        if (parentSchema instanceof SchemaObject schemaObject) {
            schemaObject.property(propertySchema);
        }
    }

    private static String defsRefPath(String defName) {
        return JSON_SCHEMA_DEFS_PREFIX + defName;
    }

    private static SchemaRef defsSchemaRef(String propertyName, String defName) {
        return ref(propertyName).ref(defsRefPath(defName));
    }

    private static SchemaObject componentRefVariantSchema(Boolean required) {
        var refProperty = string($_REF);
        if (required != null) {
            refProperty.required(required);
        }

        return object()
                .title("componentRef")
                .additionalProperties(false)
                .property(refProperty);
    }

    private enum ScalarSchemaKind {
        NONE,
        STRING,
        BOOLEAN,
        INTEGER,
        NUMBER
    }

    private ScalarSchemaKind getScalarSchemaKind(ChildElementInfo childSpec) {
        if (childSpec.getTypeDeclaration() == null) {
            return ScalarSchemaKind.NONE;
        }

        if (childSpec.getTypeDeclaration().getKind() == ENUM) {
            return ScalarSchemaKind.STRING;
        }
        String qualifiedName = childSpec.getTypeDeclaration().getQualifiedName().toString();

        return switch (qualifiedName) {
            case "java.lang.String" -> ScalarSchemaKind.STRING;
            case "java.lang.Boolean" -> ScalarSchemaKind.BOOLEAN;
            case "java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.lang.Byte" -> ScalarSchemaKind.INTEGER;
            case "java.lang.Double", "java.lang.Float" -> ScalarSchemaKind.NUMBER;
            default -> ScalarSchemaKind.NONE;
        };
    }

    private void ensureFlowParserDefinition(AbstractSchema<?> flowItemSchema) {
        if (flowDefCreated) {
            return;
        }

        schema.definition(array(FLOW_PARSER_DEF_NAME).items(flowItemSchema));
        flowDefCreated = true;
    }

    // For description. Probably we'll include that later. (Temporarily deactivated!)
    private String getDescriptionAsText(AbstractJavadocedInfo elementInfo) {
        return escapeJsonContent(getDescriptionContent(elementInfo).replaceAll("<[^>]+>", "").replaceAll("\\s+", " ").trim());
    }

    // For description. Probably we'll include that later. (Temporarily deactivated!)
    private String getDescriptionAsHtml(AbstractJavadocedInfo elementInfo) {
        return escapeJsonContent(getDescriptionContent(elementInfo).replaceAll("\\s+", " ").trim());
    }
}
