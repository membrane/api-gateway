/* Copyright 2013 predic8 GmbH, www.predic8.com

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

import com.predic8.membrane.annot.generator.*;
import com.predic8.membrane.annot.generator.kubernetes.KubernetesBootstrapper;
import com.predic8.membrane.annot.model.*;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic.Kind;
import javax.tools.FileObject;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.util.*;
import java.util.Map.Entry;
import java.util.stream.Stream;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;
import static javax.lang.model.element.ElementKind.ENUM;
import static javax.lang.model.element.ElementKind.ENUM_CONSTANT;
import static javax.tools.Diagnostic.Kind.ERROR;
import static javax.tools.StandardLocation.CLASS_OUTPUT;

/**
 * The annotation processor for the annotations defining Membrane's configuration language ({@link MCMain} and others).
 *
 * <ul>
 * <li>validates the correct usage of the annotations (not everything is checked, though)</li>
 * <li>generates the XML schema file for the declared namespace</li>
 * <li>generates parser classes for Spring-based deployments</li>
 * <li>generates the documentation of the language as an XML file
 * (if the MEMBRANE_GENERATE_DOC_DIR environment variable is set), based on the annotations and javadoc.</li>
 * </ul>
 */
@SupportedAnnotationTypes(value = {"com.predic8.membrane.annot.*"})
public class SpringConfigurationXSDGeneratingAnnotationProcessor extends AbstractProcessor {

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    private static final String CACHE_FILE_FORMAT_VERSION = "1";

    private void log(String message) {
        //processingEnv.getMessager().printMessage(Kind.NOTE, message);  // for Eclipse
        //System.out.println(message); // for Maven command line
    }

    @SuppressWarnings("unchecked")
    private void read() {
        if (cache != null)
            return;

        cache = new HashMap<>();

        try {
            FileObject o = processingEnv.getFiler().getResource(CLASS_OUTPUT, "", "META-INF/membrane.cache");
            try (BufferedReader r = new BufferedReader(o.openReader(false))) {
                if (!CACHE_FILE_FORMAT_VERSION.equals(r.readLine()))
                    return;
                HashSet<Element> currentSet = null;
                Class<? extends Annotation> annotationClass = null;
                while (true) {
                    String line = r.readLine();
                    if (line == null)
                        break;
                    if (line.startsWith(" ")) {
                        line = line.substring(1);
                        TypeElement element = null;
                        try {
                            element = processingEnv.getElementUtils().getTypeElement(line);
                        } catch (RuntimeException e) {
                            // do nothing (Eclipse)
                        }
                        if (element != null) {
                            if (element.getAnnotation(annotationClass) != null)
                                Objects.requireNonNull(currentSet).add(element);
                        }
                    } else {
                        try {
                            annotationClass = (Class<? extends Annotation>) getClass().getClassLoader().loadClass(line);
                        } catch (ClassNotFoundException e) {
                            throw new RuntimeException(e);
                        }
                        currentSet = new HashSet<>();
                        cache.put(annotationClass, currentSet);
                    }
                }
            }
        } catch (FileNotFoundException e) {
            // do nothing (Maven)
        } catch (IOException e) {
            // do nothing (Eclipse)
        }

        for (Set<Element> e : cache.values()) {
            String status = "read " + e.size();
            log(status);
        }

    }

    private void write() {
        try {
            FileObject o = processingEnv.getFiler().createResource(CLASS_OUTPUT, "", "META-INF/membrane.cache");
            try (BufferedWriter bw = new BufferedWriter(o.openWriter())) {
                bw.write("1\n");

                for (Entry<Class<? extends Annotation>, HashSet<Element>> e : sortedByAnnotationName(cache)) {
                    bw.write(e.getKey().getName());
                    bw.write("\n");
                    for (Element f : sortedByQualifiedName(e.getValue())) {
                        bw.write(" ");
                        bw.write(((TypeElement) f).getQualifiedName().toString());
                        bw.write("\n");
                    }
                }
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private HashMap<Class<? extends Annotation>, HashSet<Element>> cache;

    private Set<? extends Element> getCachedElementsAnnotatedWith(RoundEnvironment roundEnv, Class<? extends Annotation> annotation) {
        //FileObject o = processingEnv.getFiler().createResource(StandardLocation.CLASS_OUTPUT, "META-INF", "membrane.cache");
        if (cache == null)
            read();

        HashSet<Element> result = cache.get(annotation);
        if (result == null) {
            // update cache
            cache.put(annotation, result = new HashSet<>(roundEnv.getElementsAnnotatedWith(annotation)));
        } else {
            for (Element e : roundEnv.getElementsAnnotatedWith(annotation)) {
                result.remove(e);
                result.add(e);
            }
        }

        return result;
    }

    /**
     * Orders elements by qualified name, so that the generated XSD, JSON schema, parsers and the
     * cache file do not depend on the hash-based iteration order of the annotation cache.
     */
    private static List<Element> sortedByQualifiedName(Set<? extends Element> elements) {
        List<Element> sorted = new ArrayList<>(elements);
        sorted.sort(Comparator.comparing(e -> ((TypeElement) e).getQualifiedName().toString()));
        return sorted;
    }

    /**
     * The cache's own key order is hash-based too, so the annotation classes are sorted by name
     * before being written.
     */
    private static List<Entry<Class<? extends Annotation>, HashSet<Element>>> sortedByAnnotationName(
            Map<Class<? extends Annotation>, HashSet<Element>> cache) {
        List<Entry<Class<? extends Annotation>, HashSet<Element>>> sorted = new ArrayList<>(cache.entrySet());
        sorted.sort(Comparator.comparing(e -> e.getKey().getName()));
        return sorted;
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        // An instance is create per compiler call and not kept for the next incremental compilation.
        //
        // Use "roundEnv.getRootElements()" to get root elements (=classes) changed since last round.
        // Use "processingEnv.getElementUtils().getTypeElement(className)" to get the TypeElement of any class (changed or not).
        // "annotations.size()" equals the number of our annotations found in the "roundEnv.getRootElement()" classes.
        //
        // * rounds are repeated until nothing is filed (=created) any more
        // * resources (and java files?) may only be filed in one round
        // * in the last round, "roundEnv.processingOver()" is true
        try {

            String status = "process() a=" + annotations.size() +
                            " r=" + roundEnv.getRootElements().size() +
                            " h=" + hashCode() +
                            (roundEnv.processingOver() ? " processing-over" : " ");
            log(status);

            read();
            if (roundEnv.processingOver())
                write();

            if (!annotations.isEmpty()) { // a class with one of our annotation needs to be compiled

                status = "working with " + getCachedElementsAnnotatedWith(roundEnv, MCMain.class).size() + " and " + getCachedElementsAnnotatedWith(roundEnv, MCElement.class).size();
                log(status);

                Model m = new Model();

                List<Element> mcmains = sortedByQualifiedName(getCachedElementsAnnotatedWith(roundEnv, MCMain.class));
                if (mcmains.isEmpty()) {
                    processingEnv.getMessager().printMessage(Kind.WARNING, "@MCMain was nowhere found.");
                    return true;
                }
                for (Element element : mcmains) {
                    MainInfo main = new MainInfo();
                    main.setElement((TypeElement) element);
                    main.setAnnotation(element.getAnnotation(MCMain.class));
                    m.getMains().add(main);
                }

                for (Element e : sortedByQualifiedName(getCachedElementsAnnotatedWith(roundEnv, MCElement.class))) {
                    ElementInfo ii = new ElementInfo();
                    ii.setElement((TypeElement) e);
                    ii.setAnnotation(e.getAnnotation(MCElement.class));
                    MainInfo main = ii.getMain(m);
                    main.getIis().add(ii);

                    main.getElements().put(ii.getElement(), ii);
                    if (main.getIds().containsKey(ii.getId()))
                        throw new ProcessingException("Duplicate element id \"" + ii.getId() + "\". Please assign one using @MCElement(id=\"...\").", e, main.getIds().get(ii.getId()).getElement());
                    main.getIds().put(ii.getId(), ii);

                    scan(main, ii);

                    if (ii.getAnnotation().component() && ii.getAnnotation().topLevel())
                        throw new ProcessingException("@MCElement(topLevel=true) cannot be a component.", ii.getElement());

                    if (ii.getAnnotation().component())
                        main.getComponents().put(ii.getAnnotation().name(), ii);

                    validateNoEnvelope(ii);
                    validateCollapsed(ii);

                    if (ii.getTci() != null && !ii.getAnnotation().mixed())
                        throw new ProcessingException("@MCTextContent requires @MCElement(..., mixed=true) on the class.", ii.getElement());
                    if (ii.getTci() == null && ii.getAnnotation().mixed())
                        throw new ProcessingException("@MCElement(..., mixed=true) requires @MCTextContent on a property.", ii.getElement());
                }

                for (MainInfo main : m.getMains()) {

                    for (Entry<TypeElement, ChildElementDeclarationInfo> f : main.getChildElementDeclarations().entrySet()) {
                        ChildElementDeclarationInfo cedi = f.getValue();
                        ElementInfo ei = main.getElements().get(f.getKey());

                        if (ei != null)
                            cedi.getElementInfo().add(ei); // e.g. SSLParser
                        else {
                            boolean targetIsObject = processingEnv.getTypeUtils().isSameType(f.getKey().asType(), processingEnv.getElementUtils().getTypeElement("java.lang.Object").asType());
                            // e.g. AuthorizationService
                            for (Entry<TypeElement, ElementInfo> e : main.getElements().entrySet()) {
                                if (!processingEnv.getTypeUtils().isAssignable(e.getKey().asType(), f.getKey().asType()))
                                    continue;
                                if (targetIsObject && !isComponent(e.getKey()))
                                    continue; // only allow component MCElements for Object
                                cedi.getElementInfo().add(e.getValue());
                            }
                        }

                        for (ElementInfo ei2 : cedi.getElementInfo())
                            ei2.addUsedBy(f.getValue());

                        if (cedi.getElementInfo().isEmpty() && cedi.isRaiseErrorWhenNoSpecimen() && f.getKey().getKind() != ENUM) {
                            processingEnv.getMessager().printMessage(ERROR, "@MCChildElement references " + f.getKey().getQualifiedName() + ", but there is no @MCElement among it and its subclasses.", f.getKey());
                            return true;
                        }
                    }
                }

                for (MainInfo main : m.getMains()) {
                    for (Entry<TypeElement, ElementInfo> f : main.getElements().entrySet()) {
                        ElementInfo ei2 = main.getComponents().get(f.getKey().getAnnotation(MCElement.class).name());
                        if (ei2 != null && f.getValue() != ei2 && f.getValue().getAnnotation().component())
                            throw new ProcessingException("Duplicate component @MCElement name. Make at least one @MCElement(component=false,...) .", f.getKey(), ei2.getElement());

                        List<String> uniquenessErrors = getUniquenessError(f.getValue(), main);
                        if (!uniquenessErrors.isEmpty())
                            throw new ProcessingException(String.join(System.lineSeparator(), uniquenessErrors), f.getValue().getElement());
                    }
                    if (main.getElements().isEmpty()) {
                        processingEnv.getMessager().printMessage(ERROR, "@MCMain but no @MCElement found.", mcmains.iterator().next());
                        return true;
                    }
                }

                process(m);
            }

            return true;
        } catch (IOException e) {
            throw new RuntimeException(e);
        } catch (ProcessingException e1) {
            for (int i = 0; i < e1.getElements().length; i++)
                processingEnv.getMessager().printMessage(ERROR, i == 0 ? e1.getMessage() : "also here", e1.getElements()[i]);
            return true;
        }
    }

    private static void validateNoEnvelope(ElementInfo ii) {
        if (ii.getAnnotation().noEnvelope()) {
            if (ii.getAnnotation().mixed())
                throw new ProcessingException("@MCElement(..., noEnvelope=true, mixed=true) is invalid.", ii.getElement());
            if (ii.getChildElementSpecs().size() != 1)
                throw new ProcessingException("@MCElement(noEnvelope=true) requires exactly one @MCChildElement.", ii.getElement());
            if (!ii.getChildElementSpecs().getFirst().isList())
                throw new ProcessingException("@MCElement(noEnvelope=true) requires its @MCChildElement() to be a List or Collection.", ii.getElement());
            if (!ii.getAis().isEmpty())
                throw new ProcessingException("@MCElement(noEnvelope=true) requires @MCAttribute to be not present.", ii.getElement());
            if (ii.getOai() != null)
                throw new ProcessingException("@MCElement(noEnvelope=true) requires @MCOtherAttributes to be not present.", ii.getElement());
            if (ii.getTci() != null)
                throw new ProcessingException("@MCElement(noEnvelope=true) requires @MCTextContent to be not present.", ii.getElement());
        }
    }

    private static void validateCollapsed(ElementInfo ii) {
        // A collapsed class has exactly one @MCAttribute OR exactly one @MCTextContent and no @MCElement or @MCAttribute.
        if (ii.getAnnotation().collapsed()) {
            int attrCount = ii.getAis().size();
            if (hasAttributeAndTextContent(attrCount, ii))
                throw new ProcessingException("@MCElement(collapsed=true) requires exactly one @MCAttribute OR exactly one @MCTextContent.", ii.getElement());
            if (attrCount != 0 && attrCount != 1)
                throw new ProcessingException("@MCElement(collapsed=true) allows only one @MCAttribute setter.", ii.getElement());
            if (!ii.getChildElementSpecs().isEmpty())
                throw new ProcessingException("@MCElement(collapsed=true) must not declare @MCChildElement.", ii.getElement());
            if (ii.getOai() != null)
                throw new ProcessingException("@MCElement(collapsed=true) must not declare @MCOtherAttributes.", ii.getElement());
        }
    }

    private static boolean hasAttributeAndTextContent(int attrCount, ElementInfo ii) {
        return (attrCount > 0 ? 1 : 0) + (ii.getTci() != null ? 1 : 0) != 1;
    }

    private boolean isComponent(TypeElement type) {
        MCElement mcElement = type.getAnnotation(MCElement.class);
        return (mcElement != null) && mcElement.component();
    }

    private List<String> getUniquenessError(ElementInfo ii, MainInfo main) {
        List<String> errors = new ArrayList<>();
        var groups = collectNameGroups(ii, main);

        // Check for duplicates within a group
        for (var g : groups) {
            var dups = duplicates(g.names());
            if (!dups.isEmpty()) {
                errors.add("Duplicate " + g.label() + ": " + String.join(", ", dups));
            }
        }

        Map<String, Set<String>> index = new TreeMap<>();
        for (var g : groups) {
            // use a set to avoid inflating clashes due to internal duplicates
            for (String n : new TreeSet<>(g.names())) {
                index.computeIfAbsent(n, __ -> new TreeSet<>()).add(g.label());
            }
        }
        index.forEach((name, usedIn) -> {
            if (usedIn.size() > 1) {
                errors.add("Name clash: '" + name + "' used by " + String.join(" & ", usedIn));
            }
        });

        return errors;
    }

    private List<NameGroup> collectNameGroups(ElementInfo ii, MainInfo main) {
        var groups = new ArrayList<NameGroup>();
        groups.add(group("attributes", attributeNames(ii)));
        groups.add(group("textContent", textContentNames(ii)));
        groups.addAll(childElementNames(ii, main));
        return groups.stream().filter(g -> !g.names().isEmpty()).toList();
    }

    private Stream<String> textContentNames(ElementInfo ii) {
        if (ii.getTci() != null) {
            return ii.getTci().getPropertyName().lines();
        }
        return Stream.<String>builder().build();
    }

    private NameGroup group(String label, Stream<String> names) {
        return new NameGroup(
                label,
                names.filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).toList()
        );
    }

    private record NameGroup(String label, List<String> names) {
    }

    private List<String> duplicates(Collection<String> names) {
        return names.stream()
                .collect(groupingBy(identity(), counting()))
                .entrySet().stream()
                .filter(e -> e.getValue() > 1)
                .map(Entry::getKey)
                .sorted()
                .toList();
    }


    private Stream<String> attributeNames(ElementInfo ii) {
        return ii.getAis().stream()
                .map(AttributeInfo::getXMLName)
                .filter(n -> n != null && !n.isBlank())
                .map(String::trim);
    }

    private ArrayList<NameGroup> childElementNames(ElementInfo ii, MainInfo main) {
        var groups = new ArrayList<NameGroup>();

        for (ChildElementInfo cei : ii.getChildElementSpecs()) {
            var names = new ArrayList<String>();
            if (cei.isList()) {
                // e.g. api.interceptors
                names.add(cei.getPropertyName());
                var decl = main.getChildElementDeclarations().get(cei.getTypeDeclaration());
                if (decl != null) {
                    var dupes = getDupes(decl);
                    if (!dupes.isEmpty()) {
                        throw new ProcessingException(
                                "Duplicate child names for setter '" + cei.getPropertyName() + "': "
                                + String.join(", ", dupes),
                                cei.getTypeDeclaration());
                    }
                }
            } else {
                // e.g. api.path, oauth2resource2.google
                for (ElementInfo ei : main.getChildElementDeclarations().get(cei.getTypeDeclaration()).getElementInfo()) {
                    names.add(ei.getAnnotation().name());
                }
            }

            groups.add(new NameGroup("childElement '" + cei.getPropertyName() + "'", names));
        }
        return groups;
    }

    private static List<String> getDupes(ChildElementDeclarationInfo decl) {
        return decl.getElementInfo().stream()
                .map(ei -> {
                    var ann = ei.getAnnotation();
                    return ann == null ? null : ann.name();
                })
                .filter(n -> n != null && !n.isBlank())
                .map(String::trim)
                .collect(groupingBy(identity(),
                        counting()))
                .entrySet().stream()
                .filter(e -> e.getValue() > 1)
                .map(Entry::getKey)
                .sorted()
                .toList();
    }


    private static final String REQUIRED = "com.predic8.membrane.annot.Required";

    private void scan(MainInfo main, ElementInfo ii) {
        final var exclusions = new InheritedExclusions(ii);
        scan(main, ii, ii.getElement(), exclusions);
        exclusions.checkAllInherited();
    }

    private void scan(MainInfo main, ElementInfo ii, TypeElement te, InheritedExclusions exclusions) {
        TypeMirror superclass = te.getSuperclass();
        if (superclass instanceof DeclaredType)
            scan(main, ii, (TypeElement) ((DeclaredType) superclass).asElement(), exclusions);

        for (Element e2 : te.getEnclosedElements()) {
            validateMcSetterReturnType(e2);
            MCAttribute a = e2.getAnnotation(MCAttribute.class);
            if (a != null) {
                AttributeInfo ai = new AttributeInfo();
                ai.setAnnotation(a);
                ai.setE((ExecutableElement) e2);
                if (!exclusions.excludes(te, ai.getXMLName())) {
                    ai.setRequired(isRequired(e2));
                    ii.getAis().add(ai);
                    ii.setHasIdField(ii.isHasIdField() || ai.getXMLName().equals("id"));

                    validateEnumAttribute(ai);
                }
            }
            MCOtherAttributes d = e2.getAnnotation(MCOtherAttributes.class);
            if (d != null) {
                OtherAttributesInfo oai = new OtherAttributesInfo();
                oai.setOtherAttributesSetter((ExecutableElement) e2);
                ii.setOai(oai);
            }
            MCChildElement b = e2.getAnnotation(MCChildElement.class);
            if (b != null) {
                ChildElementInfo cei = new ChildElementInfo();
                cei.setEi(ii);
                cei.setAnnotation(b);
                cei.setE((ExecutableElement) e2);
                List<? extends VariableElement> parameters = cei.getE().getParameters();
                if (parameters.isEmpty())
                    throw new ProcessingException("Setter must have exactly one parameter.", e2);
                TypeMirror setterArgType = parameters.getFirst().asType();
                if (!(setterArgType instanceof DeclaredType))
                    throw new ProcessingException("Setter argument must be of an @MCElement-annotated type.", parameters.getFirst());
                cei.setTypeDeclaration((TypeElement) ((DeclaredType) setterArgType).asElement());
                cei.setPropertyName(AnnotUtils.dejavaify(e2.getSimpleName().toString().substring(3)));
                cei.setRequired(isRequired(e2));

                // unwrap "java.util.List<?>" and "java.util.Collection<?>"
                if (cei.getTypeDeclaration().getQualifiedName().toString().startsWith("java.util.List") ||
                    cei.getTypeDeclaration().getQualifiedName().toString().startsWith("java.util.Collection")) {
                    cei.setTypeDeclaration((TypeElement) ((DeclaredType) ((DeclaredType) setterArgType).getTypeArguments().getFirst()).asElement());
                    cei.setList(true);
                }

                if (!exclusions.excludes(te, childElementKey(cei)))
                    addChildElement(main, ii, cei);
            }
            MCTextContent c = e2.getAnnotation(MCTextContent.class);
            if (c != null) {
                TextContentInfo tci = new TextContentInfo();
                tci.setPropertyName(AnnotUtils.dejavaify(e2.getSimpleName().toString().substring(3)));
                ii.setTci(tci);
            }
        }
        HashSet<Integer> childOrders = new HashSet<>();
        for (ChildElementInfo cei : ii.getChildElementSpecs()) {
            if (!childOrders.add(cei.getAnnotation().order()))
                throw new ProcessingException("@MCChildElement(order=...) must be unique.", cei.getE());
        }
        Collections.sort(ii.getChildElementSpecs());
    }

    /**
     * @return The key of the child element in the configuration: the property name of a list, else the element
     * name of the setter's type. Null, if the type is not an element: the keys are those of its subclasses then.
     */
    private static String childElementKey(ChildElementInfo cei) {
        if (cei.isList())
            return cei.getPropertyName();
        final var element = cei.getTypeDeclaration().getAnnotation(MCElement.class);
        return element != null ? element.name() : null;
    }

    private static void addChildElement(MainInfo main, ElementInfo ii, ChildElementInfo cei) {
        ii.getChildElementSpecs().add(cei);

        ChildElementDeclarationInfo cedi;
        if (!main.getChildElementDeclarations().containsKey(cei.getTypeDeclaration())) {
            cedi = new ChildElementDeclarationInfo();
            cedi.setTarget(cei.getTypeDeclaration());
            cedi.setRaiseErrorWhenNoSpecimen(!cei.getAnnotation().allowForeign());

            main.getChildElementDeclarations().put(cei.getTypeDeclaration(), cedi);
        } else {
            cedi = main.getChildElementDeclarations().get(cei.getTypeDeclaration());
            cedi.setRaiseErrorWhenNoSpecimen(cedi.isRaiseErrorWhenNoSpecimen() || !cei.getAnnotation().allowForeign());
        }
        cedi.addUsedBy(cei);
    }

    /**
     * The keys an element excludes from those it inherits, see {@link MCElement#excludeInherited()}.
     */
    private static final class InheritedExclusions {

        private final ElementInfo element;
        private final Set<String> keys;
        private final Set<String> inherited = new HashSet<>();

        InheritedExclusions(ElementInfo element) {
            this.element = element;
            this.keys = Set.copyOf(Arrays.asList(element.getAnnotation().excludeInherited()));
        }

        /**
         * @param declaringType The type that declares the setter of the key
         * @return Whether the element excludes the key
         */
        boolean excludes(TypeElement declaringType, String key) {
            if (key == null || !keys.contains(key))
                return false;
            if (declaringType.equals(element.getElement()))
                throw new ProcessingException("excludeInherited of %s names a key it declares itself: '%s'."
                        .formatted(element.getAnnotation().name(), key), element.getElement());
            inherited.add(key);
            return true;
        }

        void checkAllInherited() {
            final var notInherited = keys.stream()
                    .filter(key -> !inherited.contains(key))
                    .sorted()
                    .map("'%s'"::formatted)
                    .toList();
            if (!notInherited.isEmpty())
                throw new ProcessingException("excludeInherited of %s names keys it does not inherit: %s."
                        .formatted(element.getAnnotation().name(), String.join(", ", notInherited)), element.getElement());
        }
    }

    private void validateMcSetterReturnType(Element e2) {
        if (!(e2 instanceof ExecutableElement executableElement))
            return;
        String annotationName = getMcSetterAnnotationName(e2);
        if (annotationName == null)
            return;
        if (executableElement.getReturnType().getKind() != TypeKind.VOID)
            throw new ProcessingException("Setter annotated with @" + annotationName + " must return void.", e2);
    }

    private String getMcSetterAnnotationName(Element e2) {
        if (e2.getAnnotation(MCAttribute.class) != null)
            return "MCAttribute";
        if (e2.getAnnotation(MCChildElement.class) != null)
            return "MCChildElement";
        if (e2.getAnnotation(MCTextContent.class) != null)
            return "MCTextContent";
        if (e2.getAnnotation(MCOtherAttributes.class) != null)
            return "MCOtherAttributes";
        return null;
    }

    private boolean isRequired(Element e2) {
        for (AnnotationMirror am : e2.getAnnotationMirrors())
            if (((TypeElement) am.getAnnotationType().asElement()).getQualifiedName().toString().equals(REQUIRED))
                return true;
        return false;
    }

    public void process(Model m) throws IOException {
        if (new ComponentClassGenerator(processingEnv).writeJava(m))
            return; // we will be called again to handle the newly generated class.
        if (new BeanClassGenerator(processingEnv).writeJava(m))
            return; // we will be called again to handle the newly generated class.
        if (new IncludeListClassGenerator(processingEnv).writeJava(m))
            return; // we will be called again to handle the newly generated class.
        new Schemas(processingEnv).writeXSD(m);
        new KubernetesBootstrapper(processingEnv).boot(m);
        new JsonSchemaGenerator(processingEnv).write(m);
        new Parsers(processingEnv).writeParsers(m);
        new Parsers(processingEnv).writeParserDefinitior(m);
        new HelpReference(processingEnv).writeHelp(m);
        new NamespaceInfo(processingEnv).writeInfo(m);
        new YamlDocsGenerator(processingEnv).write(m);
    }

    private void validateEnumAttribute(AttributeInfo ai) {
        List<? extends VariableElement> params = ai.getE().getParameters();
        if (params.size() != 1) return;
        var paramType = params.getFirst().asType();
        if (paramType.getKind() != TypeKind.DECLARED) return;
        TypeElement paramTypeElement = (TypeElement) processingEnv.getTypeUtils().asElement(paramType);
        if (paramTypeElement.getSuperclass().getKind() == TypeKind.DECLARED) {
            TypeElement superClass = (TypeElement) processingEnv.getTypeUtils().asElement(paramTypeElement.getSuperclass());
            if ("java.lang.Enum".equals(superClass.getQualifiedName().toString())) {
                validateEnumConstantsUppercase(paramTypeElement);
            }
        }
    }

    private void validateEnumConstantsUppercase(TypeElement enumType) {
        for (Element enclosed : enumType.getEnclosedElements()) {
            if (enclosed.getKind() == ENUM_CONSTANT) {
                String name = enclosed.getSimpleName().toString();
                if (!name.equals(name.toUpperCase(Locale.ROOT))) {
                    throw new ProcessingException("Enum constant '" + name + "' in " + enumType.getQualifiedName() +
                                                  " must be uppercase. Found: " + name + ", expected: " + name.toUpperCase(Locale.ROOT), enclosed);
                }
            }
        }
    }
}
