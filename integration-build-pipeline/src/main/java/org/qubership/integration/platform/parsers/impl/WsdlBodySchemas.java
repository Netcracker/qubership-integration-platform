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

    WsdlBodySchemas(Collection<SpecificationSource> sources, SpecificationSource mainSource) {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultNSInstance();
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        try {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler() {
                @Override
                public void fatalError(SAXParseException error) throws SAXException {
                    throw error;
                }
            });
            Map<Path, SpecificationSource> available = new LinkedHashMap<>();
            sources.forEach(source -> available.put(sourcePath(source), source));
            Map<Path, List<Element>> documents = new LinkedHashMap<>();
            readDocument(sourcePath(mainSource), available, documents, builder);
            Set<SchemaScope> visited = new HashSet<>();
            documents.forEach((file, schemas) -> schemas.forEach(schema -> index(file, schema, "", documents, visited)));
        } catch (ParserConfigurationException error) {
            throw new SpecificationParserException("Cannot read WSDL message schemas", error);
        }
    }

    private static Path sourcePath(SpecificationSource source) {
        return Path.of(Objects.toString(source.getName(), "")).normalize();
    }

    private static void readDocument(
            Path file, Map<Path, SpecificationSource> available, Map<Path, List<Element>> documents, DocumentBuilder builder) {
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
                    Path target = file.resolveSibling(location).normalize();
                    readDocument(target, available, documents, builder);
                }
            }
        } catch (SAXException | IOException error) {
            throw new SpecificationParserException("Cannot read WSDL source '" + file + "'", error);
        }
    }

    private static String dependencyLocation(Element element) {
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
            Path file, Element schema, String includedNamespace, Map<Path, List<Element>> documents, Set<SchemaScope> visited) {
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
                    default -> { }
                }
            } else if ("include".equals(element.getLocalName())) {
                String location = element.getAttribute("schemaLocation").trim();
                if (!location.isEmpty()) {
                    Path target = file.resolveSibling(location).normalize();
                    documents.getOrDefault(target, List.of()).stream()
                            .filter(included -> !included.hasAttribute("targetNamespace")
                                    || namespace.equals(included.getAttribute("targetNamespace")))
                            .forEach(included -> index(target, included, namespace, documents, visited));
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
        Context context = new Context(JSON.objectNode(), new HashMap<>(), "");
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
            Context scope = new Context(context.definitions(), context.names(), name.getNamespaceURI());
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
        Element group = child(type, "sequence", "all", "choice");
        if (group != null) {
            return modelGroup(group, context);
        }
        Element content = child(type, "simpleContent", "complexContent");
        Element extension = content == null ? null : child(content, "extension");
        if (extension == null) {
            return JSON.objectNode().put("type", "object");
        }
        QName baseType = resolveName(extension, "base", context.namespace());
        ObjectNode base = baseType == null ? JSON.objectNode().put("type", "object") : reference(baseType, false, context);
        Element extensionGroup = child(extension, "sequence", "all", "choice");
        if (extensionGroup == null) {
            return base;
        }
        return extend(base, modelGroup(extensionGroup, context), context);
    }

    private ObjectNode extend(ObjectNode base, ObjectNode extension, Context context) {
        String pointer = base.path("$ref").textValue();
        JsonNode inherited = pointer == null ? base : context.definitions().path(pointer.substring("#/definitions/".length()));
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
        boolean choice = "choice".equals(group.getLocalName());
        ObjectNode schema = choice ? JSON.objectNode() : object();
        List<Element> entries = children(group).toList();
        List<ObjectNode> nested = new ArrayList<>();
        for (int index = 0; index < entries.size(); index++) {
            Element entry = entries.get(index);
            String kind = entry.getLocalName();
            if (!"element".equals(kind)) {
                if ("sequence".equals(kind) || "choice".equals(kind) || "all".equals(kind)) {
                    ObjectNode groupSchema = modelGroup(entry, context);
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
            String maximum = entry.getAttribute("maxOccurs").trim();
            if ("unbounded".equals(maximum) || !maximum.isEmpty() && new BigInteger(maximum).compareTo(BigInteger.ONE) > 0) {
                property = JSON.objectNode().put("type", "array").set("items", property);
            }
            ObjectNode member = choice ? object() : schema;
            String minimum = entry.getAttribute("minOccurs").trim();
            addProperty(member, name, property, minimum.isEmpty() || new BigInteger(minimum).signum() > 0);
            if (choice) {
                schema.withArrayProperty("anyOf").add(member);
            }
        }
        for (ObjectNode groupSchema : nested) {
            schema = extend(schema, groupSchema, context);
        }
        if (choice && schema.has("anyOf")) {
            List<String> properties = groupProperties(schema).distinct().toList();
            var alternatives = schema.withArrayProperty("anyOf");
            String maximum = group.getAttribute("maxOccurs").trim();
            if (maximum.isEmpty() || !"unbounded".equals(maximum) && BigInteger.ONE.equals(new BigInteger(maximum))) {
                for (JsonNode alternative : alternatives) {
                    Set<String> allowed = groupProperties(alternative).collect(Collectors.toSet());
                    forbidProperties((ObjectNode) alternative, properties.stream().filter(name -> !allowed.contains(name)).toList());
                }
            }
            if (!properties.isEmpty() && "0".equals(group.getAttribute("minOccurs").trim())) {
                forbidProperties(alternatives.addObject(), properties);
            }
        }
        return schema;
    }

    private static void forbidProperties(ObjectNode schema, List<String> names) {
        if (!names.isEmpty()) {
            var present = schema.putObject("not").putArray("anyOf");
            names.forEach(name -> present.addObject().putArray("required").add(name));
        }
    }

    private static Stream<String> groupProperties(JsonNode schema) {
        return Stream.concat(schema.path("properties").propertyStream().map(Map.Entry::getKey),
                Stream.concat(schema.path("anyOf").valueStream(), schema.path("allOf").valueStream())
                        .flatMap(WsdlBodySchemas::groupProperties));
    }

    private ObjectNode simpleType(Element type, Context context) {
        Element restriction = child(type, "restriction");
        if (restriction != null) {
            ObjectNode schema = primitive(resolveName(restriction, "base", context.namespace()));
            children(restriction).filter(facet -> facet.hasAttribute("value")).forEach(facet -> {
                String value = facet.getAttribute("value");
                switch (facet.getLocalName()) {
                    case "enumeration" -> schema.withArrayProperty("enum").add(enumerationValue(schema.path("type").asText(), value));
                    case "pattern" -> schema.put("pattern", value);
                    case "minLength", "maxLength" -> numericFacet(schema, facet.getLocalName(), value);
                    case "minInclusive" -> numericFacet(schema, "minimum", value);
                    case "maxInclusive" -> numericFacet(schema, "maximum", value);
                    case "minExclusive" -> numericFacet(schema, "exclusiveMinimum", value);
                    case "maxExclusive" -> numericFacet(schema, "exclusiveMaximum", value);
                    default -> { }
                }
            });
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

    private static JsonNode enumerationValue(String type, String value) {
        return switch (type) {
            case "integer" -> JSON.numberNode(new BigInteger(value.trim()));
            case "number" -> JSON.numberNode(new BigDecimal(value.trim()));
            case "boolean" -> JSON.booleanNode("true".equals(value.trim()) || "1".equals(value.trim()));
            default -> JSON.textNode(value);
        };
    }

    private static void numericFacet(ObjectNode schema, String field, String value) {
        try {
            schema.put(field, new BigDecimal(value.trim()));
        } catch (NumberFormatException ignored) {
            schema.putNull(field);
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

    private record Context(ObjectNode definitions, Map<Definition, String> names, String namespace) {
    }

    private record Definition(QName name, boolean element) {
    }
}
