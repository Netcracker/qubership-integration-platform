package org.qubership.integration.platform.parsers.impl;

import com.predic8.schema.Import;
import com.predic8.schema.Include;
import com.predic8.xml.util.ExternalResolver;
import com.predic8.xml.util.ResourceResolver;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.woden.WSDLException;
import org.apache.woden.WSDLReader;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.util.XmlSourceEncoding;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

@Slf4j
record WsdlSourceFiles(Collection<SpecificationSource> sources, SpecificationSource root) {
    private static final URI ARCHIVE_ROOT = URI.create("https://wsdl-archive.invalid/");

    static WsdlSourceFiles decode(Collection<SpecificationSource> sources, SpecificationSource mainSource) {
        Map<SpecificationSource, SpecificationSource> decodedSources = new LinkedHashMap<>();
        sources.forEach(source -> decodedSources.put(source, parserSource(source)));
        if (decodedSources.values().stream().map(SpecificationSource::getSource).filter(Objects::nonNull)
                .anyMatch(content -> content.contains("xml:base") || content.contains("%"))) {
            normalizeDependencyGraph(mainSource, decodedSources);
        }
        return new WsdlSourceFiles(decodedSources.values(), decodedSources.get(mainSource));
    }

    private static SpecificationSource parserSource(SpecificationSource source) {
        return source.getSource() == null ? source : new SpecificationSource(
                source.getName(), XmlSourceEncoding.parserText(source.getSource()), source.isMainSource());
    }

    private static void normalizeDependencyGraph(
            SpecificationSource root, Map<SpecificationSource, SpecificationSource> decoded) {
        List<SpecificationSource> available = orderedSources(decoded.keySet());
        Deque<SpecificationSource> pending = new ArrayDeque<>();
        Set<SpecificationSource> visited = new HashSet<>();
        pending.add(root);
        while (!pending.isEmpty()) {
            SpecificationSource source = pending.remove();
            if (visited.add(source)) {
                SpecificationSource parserSource = decoded.get(source);
                String content = normalizeDependencyLocations(parserSource.getName(), parserSource.getSource(),
                        target -> resolveSource(target, available).ifPresent(pending::add));
                decoded.put(source, new SpecificationSource(source.getName(), content, source.isMainSource()));
            }
        }
    }

    private static String normalizeDependencyLocations(String name, String content, Consumer<String> addDependency) {
        try {
            DocumentBuilder builder = WsdlSchemaIndex.newDocumentBuilder();
            Document document = builder.parse(new InputSource(new StringReader(content)));
            document.setDocumentURI(archiveUri(Path.of(Objects.toString(name, ""))).toASCIIString());
            NodeList elements = document.getElementsByTagName("*");
            for (int index = 0; index < elements.getLength(); index++) {
                Element element = (Element) elements.item(index);
                String location = WsdlSchemaIndex.dependencyLocation(element);
                if (!location.isBlank() && element.getBaseURI() != null) {
                    URI target = URI.create(element.getBaseURI()).resolve(referenceUri(location)).normalize();
                    addDependency.accept(target.toASCIIString());
                    if (ARCHIVE_ROOT.getHost().equals(target.getHost())) {
                        String attribute = XMLConstants.W3C_XML_SCHEMA_NS_URI.equals(element.getNamespaceURI())
                                ? "schemaLocation" : "location";
                        element.setAttribute(attribute, target.toASCIIString());
                    }
                }
            }
            StringWriter output = new StringWriter();
            TransformerFactory.newDefaultInstance().newTransformer().transform(new DOMSource(document), new StreamResult(output));
            return output.toString();
        } catch (SAXParseException error) {
            throw new SpecificationParserException("Cannot parse WSDL source '" + name + "' at line " + error.getLineNumber()
                    + ", column " + error.getColumnNumber() + ". " + error.getMessage(), error);
        } catch (ParserConfigurationException | SAXException | IOException | TransformerException | IllegalArgumentException error) {
            throw new SpecificationParserException("Cannot read WSDL source '" + name + "'", error);
        }
    }

    private static URI archiveUri(Path file) {
        try {
            return ARCHIVE_ROOT.resolve(new URI(null, null, file.toString().replace('\\', '/'), null));
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid WSDL archive path", e);
        }
    }

    private static URI referenceUri(String location) {
        return URI.create(location.replace('\\', '/').replace(" ", "%20"));
    }

    static Path archiveDependencyPath(Path source, String location) {
        URI target = archiveUri(source).resolve(referenceUri(location)).normalize();
        if (!ARCHIVE_ROOT.getHost().equals(target.getHost())) {
            return null;
        }
        return Path.of(target.getPath().substring(1));
    }

    static URI bundledWsdlSchema(URI uri) throws WSDLException {
        String name = switch (uri.toString()) {
            case "http://www.w3.org/2001/XMLSchema.xsd", "http://www.w3.org/2000/08/XMLSchema.xsd" -> "XMLSchema.xsd";
            case "http://www.w3.org/2001/XMLSchema.dtd" -> "XMLSchema.dtd";
            case "http://www.w3.org/2001/datatypes.dtd" -> "datatypes.dtd";
            case "http://www.w3.org/2001/xml.xsd" -> "xml.xsd";
            case "http://www.w3.org/2007/03/wsdl/wsdl20.xsd" -> "wsdl20.xsd";
            case "http://www.w3.org/2007/03/wsdl/wsdl20-extensions.xsd" -> "wsdl20-extensions.xsd";
            case "http://www.w3.org/2007/03/wsdl/wsdl20-instance.xsd" -> "wsdl20-instance.xsd";
            case "http://www.w3.org/2007/03/wsdl/http.xsd" -> "wsdl20-http.xsd";
            case "http://www.w3.org/2007/03/wsdl/soap.xsd" -> "wsdl20-soap.xsd";
            case "http://www.w3.org/2007/03/wsdl/rpc.xsd" -> "wsdl20-rpc.xsd";
            default -> null;
        };
        if (name != null) {
            return wodenResource(name);
        }
        String path = uri.toString();
        int separator = path.lastIndexOf('/');
        String candidate = path.substring(separator + 1);
        if (Set.of("XMLSchema.dtd", "datatypes.dtd", "XMLSchema.xsd", "xml.xsd", "wsdl20.xsd",
                "wsdl20-extensions.xsd", "wsdl20-instance.xsd", "wsdl20-http.xsd", "wsdl20-soap.xsd",
                "wsdl20-rpc.xsd").contains(candidate)) {
            URI bundled = wodenResource(candidate);
            if (uri.equals(bundled)) {
                return bundled;
            }
        }
        return null;
    }

    private static URI wodenResource(String name) throws WSDLException {
        try {
            return Objects.requireNonNull(WSDLReader.class.getResource("/org/apache/woden/resolver/" + name)).toURI();
        } catch (URISyntaxException error) {
            throw new WSDLException(WSDLException.CONFIGURATION_ERROR, "Cannot locate the bundled WSDL schema " + name, error);
        }
    }

    static Map<SpecificationSource, URI> materializeSources(Collection<SpecificationSource> sources, Path workingDir) {
        Map<SpecificationSource, URI> sourceUriMap = new HashMap<>();
        int index = 0;
        for (SpecificationSource source : sources) {
            if (source.getSource() == null) {
                continue;
            }
            String fileName = StringUtils.isEmpty(source.getName()) ? "source-" + index + ".wsdl" : source.getName();
            Path filePath = workingDir.resolve(fileName).normalize();
            if (!filePath.startsWith(workingDir)) {
                throw new SpecificationParserException(
                        String.format("WSDL source name '%s' resolves outside the working directory", fileName));
            }
            try {
                Files.createDirectories(filePath.getParent());
                Files.write(filePath, source.getSource().getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to write WSDL source to a temporary file", e);
            }
            sourceUriMap.put(source, filePath.toUri());
            index++;
        }
        return sourceUriMap;
    }

    static ResourceResolver buildResourceResolver(Collection<SpecificationSource> sources, String mainSourceName,
                                                   boolean storedSourcesOnly) {
        return new ExternalResolver() {
            @Override
            public Object resolve(Object input, Object baseDir) {
                if (input instanceof InputStream stream) {
                    try {
                        return fixUtf(stream);
                    } catch (IOException error) {
                        throw new UncheckedIOException("Cannot read the WSDL parser input", error);
                    }
                }
                String location = null;
                if (input instanceof Import imp) {
                    location = imp.getSchemaLocation();
                } else if (input instanceof com.predic8.wsdl.Import imp) {
                    location = imp.getLocation();
                } else if (input instanceof Include inc) {
                    location = inc.getSchemaLocation();
                } else if (input instanceof File file) {
                    location = file.getPath();
                } else if (input instanceof String s) {
                    location = s;
                }
                String resolvedLocation = location == null ? null : resolveRelativeLocation(location, baseDir);
                return Optional.ofNullable(resolvedLocation)
                        .<Object>flatMap(l -> resolveLocation(l, sources))
                        .orElseGet(() -> {
                            if (storedSourcesOnly) {
                                throw missingWsdlDependency(resolvedLocation, mainSourceName);
                            }
                            return super.resolve(input, baseDir);
                        });
            }
        };
    }

    static String parentDirectory(String name) {
        if (name == null) {
            return "";
        }
        String normalized = name.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        return slash < 0 ? "" : normalized.substring(0, slash + 1);
    }

    private static String resolveRelativeLocation(String location, Object baseDir) {
        String normalizedLocation = location.replace('\\', '/');
        if (normalizedLocation.contains("://") || normalizedLocation.startsWith("/")) {
            return normalizedLocation;
        }
        String base = baseDir == null ? "" : baseDir.toString().replace('\\', '/');
        while (base.startsWith("/")) {
            base = base.substring(1);
        }
        if (base.isEmpty() || ".".equals(base) || "./".equals(base)) {
            return Path.of(normalizedLocation).normalize().toString().replace('\\', '/');
        }
        if (!base.endsWith("/")) {
            base = base + "/";
        }
        return Path.of(base + normalizedLocation).normalize().toString().replace('\\', '/');
    }

    static List<SpecificationSource> orderedSources(Collection<SpecificationSource> sources) {
        return sources.stream().filter(source -> source.getSource() != null && source.getName() != null)
                .sorted(Comparator.comparingInt((SpecificationSource source) -> source.getName().length()).reversed())
                .toList();
    }

    static Optional<SpecificationSource> resolveSource(String location, Collection<SpecificationSource> sources) {
        String path = location.replace('\\', '/');
        URI uri = referenceUri(path);
        String decoded = uri.getPath() == null ? path : uri.getPath();
        boolean archiveUri = ARCHIVE_ROOT.getHost().equals(uri.getHost());
        boolean absoluteOrUri = path.startsWith("/") || uri.isAbsolute();
        String lookup = archiveUri ? decoded.substring(1) : decoded;
        Optional<SpecificationSource> exact = sources.stream().filter(source -> {
            String name = source.getName().replace('\\', '/');
            return lookup.equals(name) || (absoluteOrUri && !archiveUri && lookup.endsWith("/" + name));
        }).findFirst();
        if (exact.isPresent() || sources.stream().anyMatch(source -> source.getName().replace('\\', '/').contains("/"))) {
            return exact;
        }
        String basename = lookup.substring(lookup.lastIndexOf('/') + 1);
        List<SpecificationSource> matches = sources.stream().filter(source -> basename.equals(source.getName())).toList();
        return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
    }

    static SpecificationParserException missingWsdlDependency(String location, String source) {
        return new WsdlSpecificationParser.MissingWsdlDependencyException(safeWsdlName(location), safeWsdlName(source));
    }

    private static String safeWsdlName(String location) {
        if (StringUtils.isBlank(location)) {
            return "the WSDL document";
        }
        try {
            URI uri = URI.create(location.replace('\\', '/'));
            String path = uri.getPath();
            if (path == null) {
                return "the WSDL document";
            }
            String name = uri.isAbsolute() || uri.getRawAuthority() != null || path.startsWith("/")
                    ? path.substring(path.lastIndexOf('/') + 1) : path;
            return StringUtils.defaultIfBlank(name, "the WSDL document");
        } catch (IllegalArgumentException e) {
            return "the WSDL document";
        }
    }

    private static Optional<? extends InputStream> resolveLocation(String location, Collection<SpecificationSource> sources) {
        return resolveSource(location, sources)
                .map(source -> new ByteArrayInputStream(source.getSource().getBytes(StandardCharsets.UTF_8)));
    }

    static Path createWorkingDirectory() {
        try {
            return Files.createTempDirectory("wsdl-import-");
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create a temporary directory for WSDL parsing", e);
        }
    }

    static void deleteRecursively(Path directory) {
        if (directory == null || !Files.exists(directory)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.warn("Failed to delete temporary WSDL file {}", path, e);
                }
            });
        } catch (IOException e) {
            log.warn("Failed to clean up temporary WSDL directory {}", directory, e);
        }
    }
}
