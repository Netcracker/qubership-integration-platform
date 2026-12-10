package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.namespace.QName;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

final class WsdlBodySchemas {
    private static final String XSD = XMLConstants.W3C_XML_SCHEMA_NS_URI;
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private final Map<QName, Element> elements = new HashMap<>();
    private final Map<QName, Element> types = new HashMap<>();
    private final Map<QName, Element> groups = new HashMap<>();

    WsdlBodySchemas(Collection<SpecificationSource> sources, SpecificationSource mainSource) {
        this(sources, mainSource, ignored -> null);
    }

    WsdlBodySchemas(Collection<SpecificationSource> sources, SpecificationSource mainSource,
                    Function<String, SpecificationSource> fallback) {
        try {
            DocumentBuilder builder = newDocumentBuilder();
            Map<Path, SpecificationSource> available = new LinkedHashMap<>();
            sources.forEach(source -> available.put(sourcePath(source), source));
            BiFunction<Path, String, Path> resolve = (file, location) -> {
                Path target = WsdlSpecificationParser.archiveDependencyPath(file, location);
                if (target == null) {
                    SpecificationSource found = fallback.apply(location);
                    return found == null ? null : sourcePath(found);
                }
                if (available.containsKey(target)) {
                    return target;
                }
                SpecificationSource found = fallback.apply(location);
                return found == null ? target : sourcePath(found);
            };
            Map<Path, List<Element>> documents = new LinkedHashMap<>();
            readDocument(sourcePath(mainSource), available, documents, builder, resolve);
            Set<SchemaScope> visited = new HashSet<>();
            documents.forEach((file, schemas) -> schemas.forEach(schema -> index(file, schema, "", documents, visited, resolve)));
        } catch (ParserConfigurationException error) {
            throw new SpecificationParserException("Cannot read WSDL message schemas", error);
        }
    }

    static DocumentBuilder newDocumentBuilder() throws ParserConfigurationException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultNSInstance();
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler() {
            @Override
            public void fatalError(SAXParseException error) throws SAXException {
                throw error;
            }
        });
        return builder;
    }

    private static Path sourcePath(SpecificationSource source) {
        return Path.of(Objects.toString(source.getName(), "")).normalize();
    }

    private static void readDocument(
            Path file, Map<Path, SpecificationSource> available, Map<Path, List<Element>> documents, DocumentBuilder builder,
            BiFunction<Path, String, Path> resolve) {
        SpecificationSource source = available.get(file);
        if (documents.containsKey(file) || source == null || source.getSource() == null) {
            return;
        }
        try {
            var document = builder.parse(new InputSource(new StringReader(source.getSource())));
            var schemas = document.getElementsByTagNameNS(XSD, "schema");
            List<Element> roots = new ArrayList<>();
            for (int index = 0; index < schemas.getLength(); index++) {
                roots.add((Element) schemas.item(index));
            }
            documents.put(file, roots);
            var elements = document.getElementsByTagName("*");
            for (int index = 0; index < elements.getLength(); index++) {
                var element = (Element) elements.item(index);
                String location = dependencyLocation(element);
                if (!location.isBlank()) {
                    readDocument(resolve.apply(file, location), available, documents, builder, resolve);
                }
            }
        } catch (SAXException | IOException error) {
            throw new SpecificationParserException("Cannot read WSDL source '" + file + "'", error);
        }
    }

    static String dependencyLocation(Element element) {
        String name = element.getLocalName();
        String namespace = element.getNamespaceURI();
        if (XSD.equals(namespace) && ("import".equals(name) || "include".equals(name) || "redefine".equals(name))) {
            return element.getAttribute("schemaLocation");
        }
        if ("http://schemas.xmlsoap.org/wsdl/".equals(namespace) && "import".equals(name)
                || "http://www.w3.org/ns/wsdl".equals(namespace) && ("import".equals(name) || "include".equals(name))) {
            return element.getAttribute("location");
        }
        return "";
    }

    private void index(
            Path file, Element schema, String includedNamespace, Map<Path, List<Element>> documents, Set<SchemaScope> visited, BiFunction<Path, String, Path> resolve) {
        String namespace = schema.hasAttribute("targetNamespace") ? schema.getAttribute("targetNamespace") : includedNamespace;
        if (!visited.add(new SchemaScope(schema, namespace))) {
            return;
        }
        children(schema).forEach(element -> {
            String name = element.getAttribute("name");
            if (!name.isEmpty()) {
                QName qualified = new QName(namespace, name);
                switch (element.getLocalName()) {
                    case "element" -> elements.putIfAbsent(qualified, element);
                    case "simpleType", "complexType" -> types.putIfAbsent(qualified, element);
                    case "group" -> groups.putIfAbsent(qualified, element);
                    default -> { }
                }
            } else if ("include".equals(element.getLocalName())) {
                String location = element.getAttribute("schemaLocation").trim();
                if (!location.isEmpty()) {
                    Path target = resolve.apply(file, location);
                    documents.getOrDefault(target, List.of()).stream()
                            .filter(included -> !included.hasAttribute("targetNamespace")
                                    || namespace.equals(included.getAttribute("targetNamespace")))
                            .forEach(included -> index(target, included, namespace, documents, visited, resolve));
                }
            }
        });
    }

    private record SchemaScope(Element schema, String namespace) {
    }

    record Part(String name, QName element, QName type) {
    }

    JsonNode message(List<Part> parts) {
        if (parts.isEmpty()) {
            return null;
        }
        Context context = new Context(JSON.objectNode(), new HashMap<>(), "", new HashSet<>());
        ObjectNode schema = object();
        for (Part part : parts) {
            QName element = part.element();
            String name = element != null ? element.getLocalPart() : part.name();
            JsonNode property = element != null
                    ? reference(element, true, context)
                    : part.type() != null ? reference(part.type(), false, context) : primitive(null);
            addProperty(schema, name, property, true);
        }
        if (!context.definitions().isEmpty()) {
            schema.set("definitions", context.definitions());
        }
        return schema;
    }

    private ObjectNode reference(QName name, boolean element, Context context) {
        if (!element && XSD.equals(name.getNamespaceURI())) {
            return primitive(name);
        }
        Element definition = (element ? elements : types).get(name);
        if (definition == null) {
            return primitive(name);
        }
        Definition key = new Definition(name, element);
        String id = context.names().get(key);
        if (id == null) {
            String namespace = name.getNamespaceURI().isEmpty() ? "default" : name.getNamespaceURI();
            String prefix = (element ? "Element_" : "Type_") + namespace.replaceAll("[^A-Za-z0-9]+", "_");
            String base = prefix + "_" + name.getLocalPart().replaceAll("[^A-Za-z0-9_]", "_");
            id = base;
            for (int suffix = 1; context.definitions().has(id); suffix++) {
                id = base + "_" + suffix;
            }
            context.names().put(key, id);
            context.definitions().putNull(id);
            Context scope = context.inNamespace(name.getNamespaceURI());
            context.definitions().set(id, element ? elementSchema(definition, scope) : typeSchema(definition, scope));
        }
        return JSON.objectNode().put("$ref", "#/definitions/" + id);
    }

    private ObjectNode elementSchema(Element element, Context context) {
        QName type = resolveName(element, "type", context.namespace());
        if (type != null) {
            return reference(type, false, context);
        }
        Element inlineType = child(element, "complexType", "simpleType");
        return inlineType == null ? primitive(null) : typeSchema(inlineType, context);
    }

    private ObjectNode typeSchema(Element type, Context context) {
        if ("simpleType".equals(type.getLocalName())) {
            return simpleType(type, context);
        }
        Element group = child(type, "sequence", "all", "choice", "group");
        if (group != null) {
            return modelGroup(group, context);
        }
        Element content = child(type, "simpleContent", "complexContent");
        Element restriction = content != null && "complexContent".equals(content.getLocalName())
                ? child(content, "restriction") : null;
        if (restriction != null) {
            Element restrictedGroup = child(restriction, "sequence", "all", "choice", "group");
            return restrictedGroup == null ? object() : modelGroup(restrictedGroup, context);
        }
        Element extension = content == null ? null : child(content, "extension");
        if (extension == null) {
            return JSON.objectNode().put("type", "object");
        }
        QName baseType = resolveName(extension, "base", context.namespace());
        ObjectNode base = baseType == null ? JSON.objectNode().put("type", "object") : reference(baseType, false, context);
        Element extensionGroup = child(extension, "sequence", "all", "choice", "group");
        if (extensionGroup == null) {
            return base;
        }
        return extend(base, modelGroup(extensionGroup, context), context);
    }

    private ObjectNode extend(ObjectNode base, ObjectNode extension, Context context) {
        JsonNode inherited = dereference(base, context);
        var constraints = JSON.arrayNode();
        List<ObjectNode> fields = new ArrayList<>();
        for (ObjectNode part : List.of(inherited instanceof ObjectNode resolved ? resolved : base, extension)) {
            part.path("allOf").forEach(constraints::add);
            if (part.has("anyOf")) {
                constraints.add(JSON.objectNode().set("anyOf", part.path("anyOf")));
            }
            ObjectNode properties = part.deepCopy().without(List.of("anyOf", "allOf"));
            if (!properties.isEmpty()) {
                fields.add(properties);
            }
        }
        ObjectNode schema = fields.isEmpty() ? JSON.objectNode() : fields.getLast();
        if (fields.size() == 2 && "object".equals(fields.getFirst().path("type").asText())
                && "object".equals(schema.path("type").asText())) {
            schema = object();
            for (ObjectNode part : fields) {
                for (var field : part.path("properties").properties()) {
                    schema.withObjectProperty("properties").set(field.getKey(), field.getValue());
                }
                for (JsonNode name : part.path("required")) {
                    markRequired(schema, name.asText());
                }
            }
        }
        if (constraints.size() == 1 && constraints.get(0).has("anyOf")) {
            schema.set("anyOf", constraints.get(0).path("anyOf"));
        } else if (!constraints.isEmpty()) {
            schema.set("allOf", constraints);
        }
        return schema;
    }

    private ObjectNode modelGroup(Element group, Context context) {
        return modelGroup(group, context, BigInteger.ONE, BigInteger.ONE);
    }

    private ObjectNode modelGroup(Element group, Context context, BigInteger enclosingMin, BigInteger enclosingMax) {
        if ("group".equals(group.getLocalName())) {
            return referencedGroup(group, context, enclosingMin, enclosingMax);
        }
        return modelGroup(group, group, context, enclosingMin, enclosingMax);
    }

    private ObjectNode modelGroup(
            Element group, Element occurrenceSource, Context context, BigInteger enclosingMin, BigInteger enclosingMax) {
        if (isDisabled(occurrenceSource)) {
            return object();
        }
        BigInteger groupMin = occurrence(occurrenceSource, "minOccurs");
        BigInteger groupMax = multiplyMax(enclosingMax, occurrence(occurrenceSource, "maxOccurs"));
        boolean optional = BigInteger.ZERO.equals(groupMin);
        boolean choice = "choice".equals(group.getLocalName());
        BigInteger childMin = choice ? BigInteger.ONE : enclosingMin.multiply(optional ? BigInteger.ONE : groupMin);
        BigInteger childMax = choice ? BigInteger.ONE : groupMax;
        ObjectNode schema = choice ? JSON.objectNode() : object();
        List<Element> entries = children(group).toList();
        List<ObjectNode> nested = new ArrayList<>();
        for (int index = 0; index < entries.size(); index++) {
            Element entry = entries.get(index);
            if (isDisabled(entry)) {
                continue;
            }
            String kind = entry.getLocalName();
            if (!"element".equals(kind)) {
                if ("sequence".equals(kind) || "choice".equals(kind) || "all".equals(kind) || "group".equals(kind)) {
                    ObjectNode groupSchema = modelGroup(entry, context, childMin, childMax);
                    if (choice) {
                        schema.withArrayProperty("anyOf").add(groupSchema);
                    } else {
                        nested.add(groupSchema);
                    }
                }
                continue;
            }
            QName target = resolveName(entry, "ref", context.namespace());
            String name = entry.hasAttribute("name") ? entry.getAttribute("name")
                    : target == null ? "field" + (index + 1) : target.getLocalPart();
            JsonNode property = target == null ? elementSchema(entry, context) : reference(target, true, context);
            BigInteger minimum = childMin.multiply(occurrence(entry, "minOccurs"));
            BigInteger maximum = multiplyMax(childMax, occurrence(entry, "maxOccurs"));
            if (maximum == null || maximum.compareTo(BigInteger.ONE) > 0) {
                var array = JSON.objectNode().put("type", "array");
                array.set("items", property);
                if (minimum.signum() > 0) {
                    array.put("minItems", minimum);
                }
                if (maximum != null) {
                    array.put("maxItems", maximum);
                }
                property = array;
            }
            ObjectNode member = choice ? object() : schema;
            addProperty(member, name, property, minimum.signum() > 0);
            if (choice) {
                schema.withArrayProperty("anyOf").add(member);
            }
        }
        for (ObjectNode groupSchema : nested) {
            schema = extend(schema, groupSchema, context);
        }
        if (choice) {
            if (schema.has("anyOf")) {
                constrainChoice(schema, groupMax, optional);
            }
        } else if (optional) {
            allowAbsentGroup(schema);
        }
        return schema;
    }

    private ObjectNode referencedGroup(Element reference, Context context, BigInteger enclosingMin, BigInteger enclosingMax) {
        if (isDisabled(reference)) {
            return object();
        }
        QName name = resolveName(reference, "ref", context.namespace());
        Element definition = groups.get(name);
        Element particle = definition == null ? null : child(definition, "sequence", "all", "choice");
        if (particle == null || !context.activeGroups().add(name)) {
            return object();
        }
        try {
            return modelGroup(particle, reference, context.inNamespace(name.getNamespaceURI()), enclosingMin, enclosingMax);
        } finally {
            context.activeGroups().remove(name);
        }
    }

    private static BigInteger multiplyMax(BigInteger first, BigInteger second) {
        if (BigInteger.ZERO.equals(first) || BigInteger.ZERO.equals(second)) {
            return BigInteger.ZERO;
        }
        return first == null || second == null ? null : first.multiply(second);
    }

    private static boolean isDisabled(Element particle) {
        return BigInteger.ZERO.equals(occurrence(particle, "maxOccurs"));
    }

    private static BigInteger occurrence(Element particle, String attribute) {
        String value = particle.getAttribute(attribute).trim();
        return switch (value) {
            case "" -> BigInteger.ONE;
            case "unbounded" -> null;
            default -> new BigInteger(value);
        };
    }

    private static void constrainChoice(ObjectNode schema, BigInteger maximum, boolean optional) {
        List<String> properties = groupProperties(schema).map(Map.Entry::getKey).distinct().toList();
        var alternatives = schema.withArrayProperty("anyOf");
        if (BigInteger.ONE.equals(maximum)) {
            for (JsonNode alternative : alternatives) {
                Set<String> allowed = groupProperties(alternative).map(Map.Entry::getKey).collect(Collectors.toSet());
                forbidProperties((ObjectNode) alternative, properties.stream().filter(name -> !allowed.contains(name)).toList());
            }
        } else if (maximum == null || maximum.compareTo(BigInteger.ONE) > 0) {
            ObjectNode fields = JSON.objectNode();
            groupProperties(schema).forEach(field -> fields.set(field.getKey(), field.getValue()));
            schema.put("type", "object").set("properties", fields);
        }
        if (optional && !properties.isEmpty()) {
            forbidProperties(alternatives.addObject(), properties);
        }
    }

    private static void allowAbsentGroup(ObjectNode schema) {
        List<String> properties = groupProperties(schema).map(Map.Entry::getKey).distinct().toList();
        if (properties.isEmpty()) {
            return;
        }
        var present = JSON.objectNode();
        for (String keyword : List.of("required", "anyOf", "allOf")) {
            JsonNode constraint = schema.remove(keyword);
            if (constraint != null) {
                present.set(keyword, constraint);
            }
        }
        if (!present.isEmpty()) {
            var alternatives = schema.putArray("anyOf").add(present);
            forbidProperties(alternatives.addObject(), properties);
        }
    }

    private static void forbidProperties(ObjectNode schema, List<String> names) {
        if (!names.isEmpty()) {
            var present = schema.putObject("not").putArray("anyOf");
            names.forEach(name -> present.addObject().putArray("required").add(name));
        }
    }

    private static Stream<Map.Entry<String, JsonNode>> groupProperties(JsonNode schema) {
        return Stream.concat(schema.path("properties").propertyStream(),
                Stream.concat(schema.path("anyOf").valueStream(), schema.path("allOf").valueStream())
                        .flatMap(WsdlBodySchemas::groupProperties));
    }

    private ObjectNode simpleType(Element type, Context context) {
        Element restriction = child(type, "restriction");
        if (restriction != null) {
            ObjectNode schema = restrictionBase(resolveName(restriction, "base", context.namespace()), context);
            String enumerationType = schema.path("type").asText();
            List<String> patterns = new ArrayList<>();
            children(restriction).filter(facet -> facet.hasAttribute("value")).forEach(facet -> {
                String value = facet.getAttribute("value");
                switch (facet.getLocalName()) {
                    case "enumeration" -> {
                        JsonNode enumerated = enumerationValue(enumerationType, value);
                        schema.withArrayProperty("enum").add(enumerated);
                        if ("number".equals(enumerationType) && enumerated.isTextual()) {
                            schema.remove("type");
                        }
                    }
                    case "pattern" -> patterns.add(value);
                    case "minLength", "maxLength" -> numericFacet(schema, facet.getLocalName(), value);
                    case "minInclusive" -> numericBoundFacet(schema, enumerationType, "minimum", value);
                    case "maxInclusive" -> numericBoundFacet(schema, enumerationType, "maximum", value);
                    case "minExclusive" -> numericBoundFacet(schema, enumerationType, "exclusiveMinimum", value);
                    case "maxExclusive" -> numericBoundFacet(schema, enumerationType, "exclusiveMaximum", value);
                    default -> { }
                }
            });
            if (patterns.size() == 1) {
                schema.put("pattern", patterns.getFirst());
            } else if (!patterns.isEmpty()) {
                var alternatives = schema.putArray("anyOf");
                patterns.forEach(pattern -> alternatives.addObject().put("pattern", pattern));
            }
            return schema;
        }
        Element list = child(type, "list");
        if (list != null) {
            QName itemType = resolveName(list, "itemType", context.namespace());
            return JSON.objectNode().put("type", "array")
                    .set("items", itemType == null ? primitive(null) : reference(itemType, false, context));
        }
        return primitive(null);
    }

    private ObjectNode restrictionBase(QName name, Context context) {
        if (name == null) {
            return primitive(null);
        }
        ObjectNode base = reference(name, false, context);
        if (!base.has("$ref")) {
            return base;
        }
        String type = dereference(base, context).path("type").textValue();
        if (type == null) {
            return primitive(name);
        }
        var schema = JSON.objectNode().put("type", type);
        schema.putArray("allOf").add(base);
        return schema;
    }

    private static JsonNode dereference(ObjectNode schema, Context context) {
        JsonNode node = schema;
        Set<String> visited = new HashSet<>();
        String pointer = node.path("$ref").textValue();
        while (pointer != null && visited.add(pointer)) {
            node = context.definitions().path(pointer.substring("#/definitions/".length()));
            pointer = node.path("$ref").textValue();
        }
        return node;
    }

    private static JsonNode enumerationValue(String type, String value) {
        return switch (type) {
            case "integer" -> JSON.numberNode(new BigInteger(value.trim()));
            case "number" -> switch (value.trim()) {
                case "INF", "-INF", "NaN" -> JSON.textNode(value.trim());
                default -> JSON.numberNode(new BigDecimal(value.trim()));
            };
            case "boolean" -> JSON.booleanNode("true".equals(value.trim()) || "1".equals(value.trim()));
            default -> JSON.textNode(value);
        };
    }

    private static void numericBoundFacet(ObjectNode schema, String schemaType, String field, String value) {
        if (!"integer".equals(schemaType) && !"number".equals(schemaType)) {
            return;
        }
        numericFacet(schema, field, value);
    }

    private static void numericFacet(ObjectNode schema, String field, String value) {
        if (value == null) {
            return;
        }
        try {
            schema.put(field, new BigDecimal(value.trim()));
        } catch (NumberFormatException ignored) {
            // Omit non-numeric or non-finite values instead of emitting invalid null bounds.
        }
    }

    private static ObjectNode primitive(QName name) {
        ObjectNode schema = JSON.objectNode().put("type", "string");
        if (name == null || !XSD.equals(name.getNamespaceURI())) {
            return schema;
        }
        return switch (name.getLocalPart()) {
            case "boolean" -> schema.put("type", "boolean");
            case "decimal", "float", "double" -> schema.put("type", "number");
            case "byte", "short", "int", "integer", "long", "nonNegativeInteger", "positiveInteger",
                    "negativeInteger", "nonPositiveInteger", "unsignedByte", "unsignedShort", "unsignedInt",
                    "unsignedLong" -> schema.put("type", "integer");
            case "date", "time" -> schema.put("format", name.getLocalPart());
            case "dateTime" -> schema.put("format", "date-time");
            case "anyURI" -> schema.put("format", "uri");
            case "base64Binary" -> schema.put("contentEncoding", "base64");
            default -> schema;
        };
    }

    private static ObjectNode object() {
        ObjectNode schema = JSON.objectNode().put("type", "object");
        schema.putObject("properties");
        return schema;
    }

    private static void addProperty(ObjectNode schema, String name, JsonNode value, boolean required) {
        schema.withObjectProperty("properties").set(name, value);
        if (required) {
            markRequired(schema, name);
        }
    }

    private static void markRequired(ObjectNode schema, String name) {
        var required = schema.withArrayProperty("required");
        if (required.valueStream().noneMatch(entry -> name.equals(entry.asText()))) {
            required.add(name);
        }
    }

    private static QName resolveName(Element element, String attribute, String includedNamespace) {
        String name = element.getAttribute(attribute).trim();
        if (name.isEmpty()) {
            return null;
        }
        int separator = name.indexOf(':');
        String prefix = separator < 0 ? null : name.substring(0, separator);
        String namespace = element.lookupNamespaceURI(prefix);
        if (namespace == null) {
            for (Node node = element; node instanceof Element ancestor; node = node.getParentNode()) {
                if (XSD.equals(ancestor.getNamespaceURI()) && "schema".equals(ancestor.getLocalName())) {
                    namespace = ancestor.hasAttribute("targetNamespace") ? ancestor.getAttribute("targetNamespace") : includedNamespace;
                    break;
                }
            }
        }
        return new QName(Objects.toString(namespace, ""), name.substring(separator + 1));
    }

    private static Element child(Element parent, String... names) {
        for (String name : names) {
            Element match = children(parent).filter(element -> name.equals(element.getLocalName())).findFirst().orElse(null);
            if (match != null) {
                return match;
            }
        }
        return null;
    }

    private static Stream<Element> children(Element parent) {
        return Stream.iterate(parent.getFirstChild(), Objects::nonNull, Node::getNextSibling)
                .filter(node -> node instanceof Element && XSD.equals(node.getNamespaceURI()))
                .map(Element.class::cast);
    }

    private record Context(ObjectNode definitions, Map<Definition, String> names, String namespace, Set<QName> activeGroups) {
        Context inNamespace(String value) {
            return new Context(definitions, names, value, activeGroups);
        }
    }

    private record Definition(QName name, boolean element) {
    }
}
