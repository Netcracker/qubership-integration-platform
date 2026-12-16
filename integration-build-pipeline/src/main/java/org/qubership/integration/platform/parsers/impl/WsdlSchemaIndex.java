package org.qubership.integration.platform.parsers.impl;

import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.IOException;
import java.io.StringReader;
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
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.namespace.QName;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

final class WsdlSchemaIndex {
    static final String XSD = XMLConstants.W3C_XML_SCHEMA_NS_URI;
    private final Map<QName, Element> elements = new HashMap<>();
    private final Map<QName, Element> types = new HashMap<>();
    private final Map<QName, Element> groups = new HashMap<>();

    WsdlSchemaIndex(Collection<SpecificationSource> sources, SpecificationSource mainSource,
                    Function<String, SpecificationSource> fallback) {
        try {
            DocumentBuilder builder = newDocumentBuilder();
            Map<Path, SpecificationSource> available = new LinkedHashMap<>();
            sources.forEach(source -> available.put(sourcePath(source), source));
            BiFunction<Path, String, Path> resolve = (file, location) -> {
                Path target = WsdlSourceFiles.archiveDependencyPath(file, location);
                if (target != null && available.containsKey(target)) {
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
            Document document = builder.parse(new InputSource(new StringReader(source.getSource())));
            NodeList schemas = document.getElementsByTagNameNS(XSD, "schema");
            List<Element> roots = new ArrayList<>();
            for (int index = 0; index < schemas.getLength(); index++) {
                roots.add((Element) schemas.item(index));
            }
            documents.put(file, roots);
            NodeList elements = document.getElementsByTagName("*");
            for (int index = 0; index < elements.getLength(); index++) {
                Element element = (Element) elements.item(index);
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

    Element definition(QName name, boolean element) {
        return (element ? elements : types).get(name);
    }

    Element group(QName name) {
        return groups.get(name);
    }

    static Stream<Element> children(Element parent) {
        return Stream.iterate(parent.getFirstChild(), Objects::nonNull, Node::getNextSibling)
                .filter(node -> node instanceof Element && XSD.equals(node.getNamespaceURI()))
                .map(Element.class::cast);
    }
}
