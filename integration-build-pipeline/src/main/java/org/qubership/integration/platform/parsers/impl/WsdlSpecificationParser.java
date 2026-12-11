/*
 * Copyright 2024-2025 NetCracker Technology Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.qubership.integration.platform.parsers.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.predic8.schema.Import;
import com.predic8.schema.Include;
import com.predic8.soamodel.WrongGrammarException;
import com.predic8.wsdl.AbstractPortTypeMessage;
import com.predic8.wsdl.AbstractSOAPBody;
import com.predic8.wsdl.Binding;
import com.predic8.wsdl.BindingMessage;
import com.predic8.wsdl.Definitions;
import com.predic8.wsdl.Part;
import com.predic8.wsdl.Port;
import com.predic8.wsdl.WSDLParser;
import com.predic8.wsdl.WSDLParserContext;
import com.predic8.xml.util.ExternalResolver;
import com.predic8.xml.util.ResourceDownloadException;
import com.predic8.xml.util.ResourceResolver;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.woden.WSDLException;
import org.apache.woden.WSDLFactory;
import org.apache.woden.WSDLReader;
import org.apache.woden.internal.resolver.SimpleURIResolver;
import org.apache.woden.wsdl20.Description;
import org.apache.woden.wsdl20.Endpoint;
import org.apache.woden.wsdl20.InterfaceOperation;
import org.apache.woden.wsdl20.enumeration.Direction;
import org.apache.woden.wsdl20.xml.DescriptionElement;
import org.qubership.integration.platform.parsers.Parser;
import org.qubership.integration.platform.parsers.SpecificationParser;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.model.ParsedEnvironment;
import org.qubership.integration.platform.parsers.model.ParsedEnvironmentImpl;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedOperationImpl;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.parsers.model.ParsedSystemModelImpl;
import org.qubership.integration.platform.parsers.model.wsdl.WsdlEndpoint;
import org.qubership.integration.platform.parsers.model.wsdl.WsdlParseResult;
import org.qubership.integration.platform.parsers.resolvers.wsdl.WsdlVersion;
import org.qubership.integration.platform.parsers.resolvers.wsdl.WsdlVersionParser;
import org.qubership.integration.platform.util.XmlSourceEncoding;
import org.w3c.dom.Element;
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
import java.util.Arrays;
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
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.namespace.QName;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;


/**
 * Parses a WSDL specification into a persistence-free system model.
 *
 * <p>The parser detects the WSDL version, reads the definition with the matching library
 * (soa-model for WSDL 1.1, Apache Woden for WSDL 2.0), and produces the binding operations plus the
 * service endpoints the WSDL declares as environments on the system model. It performs no
 * environment side effect and touches no catalog storage: WSDL 1.1 resolves imports in memory from
 * the supplied sources, and WSDL 2.0 materializes the sources into a private temporary directory
 * that the parser deletes before returning. The catalog reads the declared environments and
 * reconciles them against the owning system.
 */
@Slf4j
@Parser("soap")
public class WsdlSpecificationParser implements SpecificationParser {
    private static final String POST_VERB_NAME = "POST";
    private static final String DEFAULT_PATH = "";
    private static final URI ARCHIVE_ROOT = URI.create("https://wsdl-archive.invalid/");
    private static final String NO_MAIN_SOURCE_ERROR_MESSAGE = "Couldn't determine main specification source";

    private enum Output {
        SCHEMAS, LOCATORS
    }

    private final WsdlVersionParser wsdlVersionParser;

    public WsdlSpecificationParser(WsdlVersionParser wsdlVersionParser) {
        this.wsdlVersionParser = wsdlVersionParser;
    }

    /**
     * Parses the sources into a system model, picking the root file from the main-source flag the
     * caller sets on exactly one source. The declared service endpoints become the model's
     * environments; the caller reconciles them against the owning system.
     *
     * @param groupId the id of the specification group the model will belong to; unused here
     * @param sources all sources that make up the specification, including any imported files
     * @param messageHandler receives human-readable warnings raised while parsing; unused here
     * @return the parsed system model
     * @throws SpecificationParserException if no main source is flagged or the sources cannot be parsed
     */
    @Override
    public ParsedSystemModel parseSpecification(
            String groupId,
            Collection<SpecificationSource> sources,
            Consumer<String> messageHandler
    ) {
        return parseSources(sources, false, false, Output.SCHEMAS);
    }

    /**
     * Reads operations in endpoint order, including repeated bindings, to recover historical operation IDs.
     * Resolves dependencies from the supplied sources and bundled WSDL support files.
     */
    public ParsedSystemModel parseHistoricalSpecification(Collection<SpecificationSource> sources) {
        return parseSources(sources, true, true, Output.SCHEMAS);
    }

    /**
     * Reads each binding once, including declarations without endpoints.
     * Resolves dependencies from the supplied sources and bundled WSDL support files.
     */
    public ParsedSystemModel parseStoredSpecification(Collection<SpecificationSource> sources) {
        return parseSources(sources, false, true, Output.SCHEMAS);
    }

    /**
     * Reads operation identities without generating message schemas.
     * Returned metadata includes {@code bindingNamespace} when a binding name is repeated.
     * Use {@link #findUniqueBinding} to match a saved namespace even when the name is unique.
     */
    public Map<String, List<ParsedOperation>> readStoredOperationLocators(Collection<SpecificationSource> sources) {
        return parseSources(sources, false, true, Output.LOCATORS).getOperations().stream()
                .collect(Collectors.groupingBy(ParsedOperation::getName));
    }

    public static ParsedOperation findUniqueBinding(List<ParsedOperation> candidates, JsonNode locator) {
        if (locator == null || !locator.hasNonNull("binding")) {
            return null;
        }
        List<ParsedOperation> matches = candidates.stream()
                .filter(candidate -> {
                    JsonNode metadata = candidate.getSpecification();
                    String namespace = candidate instanceof BoundOperation operation
                            ? operation.namespace : metadata == null ? null : metadata.path("bindingNamespace").textValue();
                    return metadata != null && locator.path("binding").equals(metadata.path("binding"))
                            && (!locator.hasNonNull("bindingNamespace")
                            || locator.path("bindingNamespace").asText().equals(namespace))
                            && (!locator.hasNonNull("protocol") || locator.path("protocol").equals(metadata.path("protocol")));
                })
                .limit(2)
                .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private ParsedSystemModel parseSources(
            Collection<SpecificationSource> sources, boolean historical, boolean storedSourcesOnly, Output output) {
        SpecificationSource mainSource = null;
        for (SpecificationSource source : sources) {
            if (source.isMainSource()) {
                mainSource = source;
            }
        }
        if (mainSource == null) {
            throw new SpecificationParserException(NO_MAIN_SOURCE_ERROR_MESSAGE);
        }
        if (mainSource.getSource() == null) {
            throw missingWsdlSource(mainSource.getName());
        }
        ParsedSystemModel model = parse(sources, mainSource, historical, storedSourcesOnly, output).systemModel();
        ((ParsedSystemModelImpl) model).setRootSourceName(mainSource.getName());
        return model;
    }

    /**
     * Parses the sources into operations and endpoints.
     *
     * @param sources all sources that make up the specification, including any imported files
     * @param mainSource the root source to parse; must be an element of {@code sources}
     * @return the parsed operations and the declared service endpoints
     * @throws SpecificationParserException if the sources cannot be parsed
     */
    public WsdlParseResult parse(Collection<SpecificationSource> sources, SpecificationSource mainSource) {
        return parse(sources, mainSource, false, false, Output.SCHEMAS);
    }

    private WsdlParseResult parse(
            Collection<SpecificationSource> sources, SpecificationSource mainSource, boolean historical, boolean storedSourcesOnly,
            Output output) {
        Map<SpecificationSource, SpecificationSource> decodedSources = new LinkedHashMap<>();
        sources.forEach(source -> decodedSources.put(source, parserSource(source)));
        if (decodedSources.values().stream().map(SpecificationSource::getSource).filter(Objects::nonNull)
                .anyMatch(content -> content.contains("xml:base") || content.contains("%"))) {
            normalizeDependencyGraph(mainSource, decodedSources);
        }
        SpecificationSource root = decodedSources.get(mainSource);
        Collection<SpecificationSource> decoded = decodedSources.values();
        WsdlVersion wsdlVersion = wsdlVersionParser.getWSDLVersion(root.getSource());
        if (WsdlVersion.WSDL_2.equals(wsdlVersion)) {
            return parseWsdlV2(decoded, root, historical, storedSourcesOnly, output);
        }
        return parseWsdlV1(decoded, root, historical, storedSourcesOnly, output);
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
            var builder = WsdlBodySchemas.newDocumentBuilder();
            var document = builder.parse(new InputSource(new StringReader(content)));
            document.setDocumentURI(archiveUri(Path.of(Objects.toString(name, ""))).toASCIIString());
            var elements = document.getElementsByTagName("*");
            for (int index = 0; index < elements.getLength(); index++) {
                Element element = (Element) elements.item(index);
                String location = WsdlBodySchemas.dependencyLocation(element);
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
            var output = new StringWriter();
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

    private WsdlParseResult parseWsdlV1(
            Collection<SpecificationSource> sources, SpecificationSource mainSource, boolean historical, boolean storedSourcesOnly,
            Output output) {
        try {
            WSDLParser parser = new WSDLParser();
            List<SpecificationSource> dependencies = orderedSources(sources);
            parser.setResourceResolver(buildResourceResolver(dependencies, mainSource.getName(), storedSourcesOnly));

            WSDLParserContext wsdlParserContext = new WSDLParserContext();
            wsdlParserContext.setInput(new ByteArrayInputStream(mainSource.getSource().getBytes(StandardCharsets.UTF_8)));
            String baseDir = parentDirectory(mainSource.getName());
            if (!baseDir.isEmpty()) {
                wsdlParserContext.setBaseDir(baseDir);
            }

            Definitions definitions = parser.parse(wsdlParserContext);
            List<WsdlEndpoint> endpoints = collectSOAEndpoints(definitions);
            ParsedSystemModel systemModel = toSystemModel(
                    generateSOAOperationsList(definitions, new WsdlBodySchemas(sources, mainSource,
                            location -> resolveSource(location, dependencies).orElse(null)), historical, output), endpoints);
            return new WsdlParseResult(systemModel, endpoints);
        } catch (WrongGrammarException e) {
            String location = Arrays.stream(e.getLocation().toString().split("\n")).filter(StringUtils::isNotBlank)
                    .collect(Collectors.joining(", "));
            throw new SpecificationParserException(String.format("%s: %s", location, e.getMessage()));
        } catch (ResourceDownloadException e) {
            throw new SpecificationParserException(
                    String.format("Failed to get %s: %s", e.getUrl(), e.getRootCause().getMessage()));
        }
    }

    private WsdlParseResult parseWsdlV2(
            Collection<SpecificationSource> sources, SpecificationSource mainSource, boolean historical, boolean storedSourcesOnly,
            Output output) {
        Path workingDir = createWorkingDirectory();
        try {
            Map<SpecificationSource, URI> sourceUriMap = materializeSources(sources, workingDir);

            WSDLFactory factory = WSDLFactory.newInstance();
            WSDLReader reader = factory.newWSDLReader();
            reader.setFeature(WSDLReader.FEATURE_VALIDATION, true);

            SimpleURIResolver simpleURIResolver = new SimpleURIResolver();
            List<SpecificationSource> dependencies = orderedSources(sources);
            Set<URI> materialized = new HashSet<>(sourceUriMap.values());
            reader.setURIResolver(uri -> {
                URI bundled = bundledWsdlSchema(uri);
                if (bundled != null) {
                    return bundled;
                }
                if ("file".equals(uri.getScheme()) && materialized.contains(uri.normalize())) {
                    return simpleURIResolver.resolveURI(uri);
                }
                URI source = resolveSource(uri.getSchemeSpecificPart(), dependencies).map(sourceUriMap::get).orElse(null);
                if (source != null) {
                    return source;
                }
                if (storedSourcesOnly) {
                    throw missingWsdlDependency(uri.toString(), mainSource.getName());
                }
                return simpleURIResolver.resolveURI(uri);
            });

            DescriptionElement descElem = (DescriptionElement) reader.readWSDL(sourceUriMap.get(mainSource).toString());
            Description description = descElem.toComponent();

            List<WsdlEndpoint> endpoints = collectWoodenEndpoints(description);
            ParsedSystemModel systemModel = toSystemModel(
                    generateWoodenOperationsList(
                            description,
                            new WsdlBodySchemas(sources, mainSource, location -> resolveSource(location, dependencies).orElse(null)),
                            historical, output),
                    endpoints);
            return new WsdlParseResult(systemModel, endpoints);
        } catch (WSDLException e) {
            throw new SpecificationParserException(e.getMessage(), e);
        } finally {
            deleteRecursively(workingDir);
        }
    }

    private static URI bundledWsdlSchema(URI uri) throws WSDLException {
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

    private Map<SpecificationSource, URI> materializeSources(Collection<SpecificationSource> sources, Path workingDir) {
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

    private ResourceResolver buildResourceResolver(Collection<SpecificationSource> sources, String mainSourceName,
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

    private static String parentDirectory(String name) {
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

    private static List<SpecificationSource> orderedSources(Collection<SpecificationSource> sources) {
        return sources.stream().filter(source -> source.getSource() != null && source.getName() != null)
                .sorted(Comparator.comparingInt((SpecificationSource source) -> source.getName().length()).reversed())
                .toList();
    }

    private static Optional<SpecificationSource> resolveSource(String location, Collection<SpecificationSource> sources) {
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

    private static SpecificationParserException missingWsdlDependency(String location, String source) {
        return new MissingWsdlDependencyException(safeWsdlName(location), safeWsdlName(source));
    }

    public static final class MissingWsdlDependencyException extends SpecificationParserException {
        private final String dependencyName;
        private final String sourceName;

        private MissingWsdlDependencyException(String dependencyName, String sourceName) {
            super(reason(dependencyName, sourceName) + ". Include the file or correct the reference, then retry.");
            this.dependencyName = dependencyName;
            this.sourceName = sourceName;
        }

        public String reason() {
            return reason(dependencyName, sourceName);
        }

        private static String reason(String dependencyName, String sourceName) {
            return "Missing WSDL source '" + dependencyName + "' referenced by '" + sourceName + "'";
        }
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

    private static SpecificationParserException missingWsdlSource(String name) {
        return new SpecificationParserException("Missing WSDL source '" + name + "'");
    }

    private Optional<? extends InputStream> resolveLocation(String location, Collection<SpecificationSource> sources) {
        return resolveSource(location, sources)
                .map(source -> new ByteArrayInputStream(source.getSource().getBytes(StandardCharsets.UTF_8)));
    }

    private ParsedSystemModel toSystemModel(List<ParsedOperation> operations, List<WsdlEndpoint> endpoints) {
        return ParsedSystemModelImpl.builder()
                .operations(operations)
                .environments(toParsedEnvironments(endpoints))
                .build();
    }

    private List<ParsedEnvironment> toParsedEnvironments(List<WsdlEndpoint> endpoints) {
        return endpoints.stream()
                .map(endpoint -> (ParsedEnvironment) ParsedEnvironmentImpl.builder()
                        .name(endpoint.name())
                        .address(endpoint.address())
                        .build())
                .collect(Collectors.toList());
    }

    private List<ParsedOperation> generateSOAOperationsList(
            Definitions definitions, WsdlBodySchemas schemas, boolean historical, Output output) {
        List<Binding> endpointBindings = definitions
                .getServices()
                .stream()
                .flatMap(service -> service.getPorts().stream())
                .map(Port::getBinding)
                .toList();
        Stream<Binding> declaredBindings = definitions.getRegistry().getAllWsdls().stream()
                .flatMap(document -> document.getLocalBindings().stream());
        List<Binding> bindings = orderBindings(endpointBindings, declaredBindings, historical);
        var bindingCounts = bindings.stream().distinct().collect(Collectors.groupingBy(Binding::getName, Collectors.counting()));
        return bindings.stream().flatMap(binding -> binding.getOperations().stream()
                        .map(bindingOperation -> {
                            String name = bindingOperation.getName();
                            var operation = output == Output.LOCATORS ? null : definitions.getOperation(name, binding.getType());
                            JsonNode request = operation == null ? null
                                    : schemas.message(messageParts(operation.getInput(), bindingOperation.getInput()));
                            JsonNode response = operation == null ? null
                                    : schemas.message(messageParts(operation.getOutput(), bindingOperation.getOutput()));
                            String namespace = binding.getQName().getNamespaceURI();
                            return parsedOperation(name, asText(binding.getProtocol()), binding.getName(), namespace,
                                    bindingCounts.get(binding.getName()) > 1, request, response);
                        }))
                .collect(Collectors.toList());
    }

    private List<ParsedOperation> generateWoodenOperationsList(
            Description description, WsdlBodySchemas schemas, boolean historical, Output output) {
        var endpointBindings = Arrays.stream(description.getServices())
                .flatMap(service -> Arrays.stream(service.getEndpoints()))
                .map(Endpoint::getBinding)
                .toList();
        var bindings = orderBindings(endpointBindings, Arrays.stream(description.getBindings()), historical);
        var bindingCounts = bindings.stream().distinct().filter(binding -> binding.getName() != null)
                .collect(Collectors.groupingBy(binding -> binding.getName().getLocalPart(), Collectors.counting()));
        return bindings.stream().flatMap(binding -> Arrays.stream(binding.getBindingOperations())
                        .map(bindingOperation -> {
                            QName name = binding.getName();
                            String localName = name == null ? null : name.getLocalPart();
                            String namespace = name == null ? null : name.getNamespaceURI();
                            InterfaceOperation operation = output == Output.LOCATORS ? null : bindingOperation.getInterfaceOperation();
                            return parsedOperation(bindingOperation.toElement().getRef().getLocalPart(), asText(binding.getType()),
                                    localName, namespace, bindingCounts.getOrDefault(localName, 0L) > 1,
                                    output == Output.LOCATORS ? null : schemas.message(messageParts(operation, Direction.IN)),
                                    output == Output.LOCATORS ? null : schemas.message(messageParts(operation, Direction.OUT)));
                        }))
                .collect(Collectors.toList());
    }

    private static <T> List<T> orderBindings(List<T> endpointBindings, Stream<T> declaredBindings, boolean historical) {
        // Historical catalogs allocated operation IDs for each endpoint in order.
        return historical ? endpointBindings : Stream.concat(endpointBindings.stream(), declaredBindings).distinct().toList();
    }

    private static List<WsdlBodySchemas.Part> messageParts(AbstractPortTypeMessage exchange, BindingMessage bindingMessage) {
        var message = exchange == null ? null : exchange.getMessage();
        if (message == null) {
            return List.of();
        }
        List<Part> parts = bindingMessage == null ? message.getParts() : bindingMessage.getBindingElements().stream()
                .filter(AbstractSOAPBody.class::isInstance)
                .map(AbstractSOAPBody.class::cast)
                .findFirst()
                .map(AbstractSOAPBody::getParts)
                .orElseGet(message::getParts);
        return parts.stream().filter(java.util.Objects::nonNull)
                .map(part -> new WsdlBodySchemas.Part(part.getName(),
                        part.getElementPN() == null ? null : toQName(part.getQNameForPN(part.getElementPN())),
                        part.getTypePN() == null ? null : toQName(part.getQNameForPN(part.getTypePN()))))
                .toList();
    }

    private static List<WsdlBodySchemas.Part> messageParts(InterfaceOperation operation, Direction direction) {
        if (operation == null) {
            return List.of();
        }
        return Arrays.stream(operation.getInterfaceMessageReferences())
                .filter(message -> direction == message.getDirection() && message.getElementDeclaration() != null)
                .map(message -> message.getElementDeclaration().getName())
                .map(name -> new WsdlBodySchemas.Part(name.getLocalPart(), name, null))
                .toList();
    }

    private static QName toQName(Object qualifiedName) {
        return qualifiedName instanceof groovy.xml.QName name ? new QName(name.getNamespaceURI(), name.getLocalPart()) : null;
    }

    private static ParsedOperation parsedOperation(
            String name, String protocol, String binding, String bindingNamespace, boolean qualify, JsonNode request, JsonNode response) {
        ObjectNode specification = soapBindingNode(protocol, binding);
        if (qualify && bindingNamespace != null) {
            specification.put("bindingNamespace", bindingNamespace);
        }
        return new BoundOperation(name, specification, bindingNamespace, request, response);
    }

    private static final class BoundOperation extends ParsedOperationImpl {
        private final String namespace;

        private BoundOperation(String name, JsonNode specification, String namespace, JsonNode request, JsonNode response) {
            super(name, POST_VERB_NAME, DEFAULT_PATH, specification,
                    request == null ? Map.of() : Map.of("application/xml", request),
                    response == null ? Map.of() : Map.of("200", JsonNodeFactory.instance.objectNode().set("application/xml", response)));
            this.namespace = namespace;
        }
    }

    private List<WsdlEndpoint> collectSOAEndpoints(Definitions definitions) {
        return definitions.getServices()
                .stream()
                .flatMap(service -> service.getPorts().stream())
                .map(port -> new WsdlEndpoint(
                        port.getName(),
                        port.getAddress() == null ? null : port.getAddress().getLocation()))
                .collect(Collectors.toList());
    }

    private List<WsdlEndpoint> collectWoodenEndpoints(Description description) {
        return Arrays.stream(description.getServices())
                .flatMap(service -> Arrays.stream(service.getEndpoints()))
                .map(endpoint -> new WsdlEndpoint(
                        endpoint.getName() == null ? null : endpoint.getName().toString(),
                        endpoint.getAddress() == null ? null : endpoint.getAddress().toString()))
                .collect(Collectors.toList());
    }

    private Path createWorkingDirectory() {
        try {
            return Files.createTempDirectory("wsdl-import-");
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to create a temporary directory for WSDL parsing", e);
        }
    }

    private void deleteRecursively(Path directory) {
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

    /**
     * Records the SOAP binding of an operation so the catalog can type it without reparsing the WSDL.
     * WSDL 1.1 (predic8) states the protocol as a SOAP11/SOAP12/HTTP token and the binding as its name;
     * WSDL 2.0 (woden) states the protocol as the binding type URI and the binding as its QName local part.
     */
    private static ObjectNode soapBindingNode(String rawProtocol, String binding) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("protocol", normalizeProtocol(rawProtocol));
        node.put("binding", binding);
        return node;
    }

    private static String asText(Object value) {
        return value == null ? null : value.toString();
    }

    private static String normalizeProtocol(String raw) {
        if (raw == null) {
            return null;
        }
        if (StringUtils.containsIgnoreCase(raw, "soap")) {
            return "SOAP";
        }
        if (StringUtils.containsIgnoreCase(raw, "http")) {
            return "HTTP";
        }
        return raw;
    }
}
