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
import com.predic8.soamodel.WrongGrammarException;
import com.predic8.wsdl.AbstractPortTypeMessage;
import com.predic8.wsdl.AbstractSOAPBody;
import com.predic8.wsdl.Binding;
import com.predic8.wsdl.BindingMessage;
import com.predic8.wsdl.Definitions;
import com.predic8.wsdl.Message;
import com.predic8.wsdl.Operation;
import com.predic8.wsdl.Part;
import com.predic8.wsdl.Port;
import com.predic8.wsdl.WSDLParser;
import com.predic8.wsdl.WSDLParserContext;
import com.predic8.xml.util.ResourceDownloadException;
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

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.namespace.QName;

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
@Parser("soap")
public class WsdlSpecificationParser implements SpecificationParser {
    private static final String POST_VERB_NAME = "POST";
    private static final String DEFAULT_PATH = "";
    private static final String NO_MAIN_SOURCE_ERROR_MESSAGE = "Couldn't determine main specification source";

    private enum Mode {
        LIBRARY, STORED, HISTORICAL
    }

    public enum Output {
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
        return parseSources(sources, Mode.LIBRARY, Output.SCHEMAS);
    }

    /**
     * Reads operations in endpoint order, including repeated bindings, to recover historical operation IDs.
     * Resolves dependencies from the supplied sources and bundled WSDL support files.
     */
    public ParsedSystemModel parseHistoricalSpecification(Collection<SpecificationSource> sources, Output output) {
        return parseSources(sources, Mode.HISTORICAL, output);
    }

    /**
     * Reads each binding once, including declarations without endpoints.
     * Resolves dependencies from the supplied sources and bundled WSDL support files.
     */
    public ParsedSystemModel parseStoredSpecification(Collection<SpecificationSource> sources) {
        return parseSources(sources, Mode.STORED, Output.SCHEMAS);
    }

    /**
     * Reads operation identities without generating message schemas.
     * Returned metadata includes {@code bindingNamespace} when a binding name is repeated.
     * Use {@link #findUniqueBinding} to match a saved namespace even when the name is unique.
     */
    public Map<String, List<ParsedOperation>> readStoredOperationLocators(Collection<SpecificationSource> sources) {
        return parseSources(sources, Mode.STORED, Output.LOCATORS).getOperations().stream()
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
            Collection<SpecificationSource> sources, Mode mode, Output output) {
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
            throw new MissingWsdlSourceException(mainSource.getName());
        }
        ParsedSystemModel model = parse(sources, mainSource, mode, output).systemModel();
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
        return parse(sources, mainSource, Mode.LIBRARY, Output.SCHEMAS);
    }

    private WsdlParseResult parse(
            Collection<SpecificationSource> sources, SpecificationSource mainSource, Mode mode,
            Output output) {
        WsdlSourceFiles files = WsdlSourceFiles.decode(sources, mainSource);
        WsdlVersion version = wsdlVersionParser.getWSDLVersion(files.root().getSource());
        return WsdlVersion.WSDL_2.equals(version)
                ? parseWsdlV2(files.sources(), files.root(), mode, output)
                : parseWsdlV1(files.sources(), files.root(), mode, output);
    }

    private WsdlBodySchemas bodySchemas(Output output, Collection<SpecificationSource> sources,
                                        SpecificationSource mainSource, List<SpecificationSource> dependencies) {
        if (output == Output.LOCATORS) {
            return null;
        }
        return new WsdlBodySchemas(new WsdlSchemaIndex(sources, mainSource,
                location -> WsdlSourceFiles.resolveSource(location, dependencies).orElse(null)));
    }

    private WsdlParseResult parseWsdlV1(
            Collection<SpecificationSource> sources, SpecificationSource mainSource, Mode mode,
            Output output) {
        try {
            WSDLParser parser = new WSDLParser();
            List<SpecificationSource> dependencies = WsdlSourceFiles.orderedSources(sources);
            parser.setResourceResolver(WsdlSourceFiles.buildResourceResolver(dependencies, mainSource.getName(), mode != Mode.LIBRARY));

            WSDLParserContext wsdlParserContext = new WSDLParserContext();
            wsdlParserContext.setInput(new ByteArrayInputStream(mainSource.getSource().getBytes(StandardCharsets.UTF_8)));
            String baseDir = WsdlSourceFiles.parentDirectory(mainSource.getName());
            if (!baseDir.isEmpty()) {
                wsdlParserContext.setBaseDir(baseDir);
            }

            Definitions definitions = parser.parse(wsdlParserContext);
            List<WsdlEndpoint> endpoints = collectSOAEndpoints(definitions);
            ParsedSystemModel systemModel = toSystemModel(
                    generateSOAOperationsList(definitions, bodySchemas(output, sources, mainSource, dependencies), mode), endpoints);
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
            Collection<SpecificationSource> sources, SpecificationSource mainSource, Mode mode,
            Output output) {
        Path workingDir = WsdlSourceFiles.createWorkingDirectory();
        try {
            Map<SpecificationSource, URI> sourceUriMap = WsdlSourceFiles.materializeSources(sources, workingDir);

            WSDLFactory factory = WSDLFactory.newInstance();
            WSDLReader reader = factory.newWSDLReader();
            reader.setFeature(WSDLReader.FEATURE_VALIDATION, true);

            SimpleURIResolver simpleURIResolver = new SimpleURIResolver();
            List<SpecificationSource> dependencies = WsdlSourceFiles.orderedSources(sources);
            Set<URI> materialized = new HashSet<>(sourceUriMap.values());
            reader.setURIResolver(uri -> {
                URI bundled = WsdlSourceFiles.bundledWsdlSchema(uri);
                if (bundled != null) {
                    return bundled;
                }
                if ("file".equals(uri.getScheme()) && materialized.contains(uri.normalize())) {
                    return simpleURIResolver.resolveURI(uri);
                }
                URI source = WsdlSourceFiles.resolveSource(uri.getSchemeSpecificPart(), dependencies).map(sourceUriMap::get).orElse(null);
                if (source != null) {
                    return source;
                }
                if (mode != Mode.LIBRARY) {
                    throw WsdlSourceFiles.missingWsdlDependency(uri.toString(), mainSource.getName());
                }
                return simpleURIResolver.resolveURI(uri);
            });

            DescriptionElement descElem = (DescriptionElement) reader.readWSDL(sourceUriMap.get(mainSource).toString());
            Description description = descElem.toComponent();

            List<WsdlEndpoint> endpoints = collectWoodenEndpoints(description);
            ParsedSystemModel systemModel = toSystemModel(
                    generateWoodenOperationsList(
                            description,
                            bodySchemas(output, sources, mainSource, dependencies), mode),
                    endpoints);
            return new WsdlParseResult(systemModel, endpoints);
        } catch (WSDLException e) {
            throw new SpecificationParserException(e.getMessage(), e);
        } finally {
            WsdlSourceFiles.deleteRecursively(workingDir);
        }
    }

    public static final class MissingWsdlDependencyException extends SpecificationParserException {
        private final String dependencyName;
        private final String sourceName;

        MissingWsdlDependencyException(String dependencyName, String sourceName) {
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

    public static final class MissingWsdlSourceException extends SpecificationParserException {
        private final String fileName;

        public MissingWsdlSourceException(String fileName) {
            super("Missing WSDL source '" + fileName + "'");
            this.fileName = fileName;
        }

        public String fileName() {
            return fileName;
        }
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
            Definitions definitions, WsdlBodySchemas schemas, Mode mode) {
        List<Binding> endpointBindings = definitions
                .getServices()
                .stream()
                .flatMap(service -> service.getPorts().stream())
                .map(Port::getBinding)
                .toList();
        Stream<Binding> declaredBindings = definitions.getRegistry().getAllWsdls().stream()
                .flatMap(document -> document.getLocalBindings().stream());
        List<Binding> bindings = orderBindings(endpointBindings, declaredBindings, mode);
        Map<String, Long> bindingCounts = bindings.stream().distinct().collect(Collectors.groupingBy(Binding::getName, Collectors.counting()));
        return bindings.stream().flatMap(binding -> binding.getOperations().stream()
                        .map(bindingOperation -> {
                            String name = bindingOperation.getName();
                            Operation operation = schemas == null ? null : definitions.getOperation(name, binding.getType());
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
            Description description, WsdlBodySchemas schemas, Mode mode) {
        List<org.apache.woden.wsdl20.Binding> endpointBindings = Arrays.stream(description.getServices())
                .flatMap(service -> Arrays.stream(service.getEndpoints()))
                .map(Endpoint::getBinding)
                .toList();
        List<org.apache.woden.wsdl20.Binding> bindings = orderBindings(endpointBindings, Arrays.stream(description.getBindings()), mode);
        Map<String, Long> bindingCounts = bindings.stream().distinct().filter(binding -> binding.getName() != null)
                .collect(Collectors.groupingBy(binding -> binding.getName().getLocalPart(), Collectors.counting()));
        return bindings.stream().flatMap(binding -> Arrays.stream(binding.getBindingOperations())
                        .map(bindingOperation -> {
                            QName name = binding.getName();
                            String localName = name == null ? null : name.getLocalPart();
                            String namespace = name == null ? null : name.getNamespaceURI();
                            InterfaceOperation operation = schemas == null ? null : bindingOperation.getInterfaceOperation();
                            return parsedOperation(bindingOperation.toElement().getRef().getLocalPart(), asText(binding.getType()),
                                    localName, namespace, bindingCounts.getOrDefault(localName, 0L) > 1,
                                    schemas == null ? null : schemas.message(messageParts(operation, Direction.IN)),
                                    schemas == null ? null : schemas.message(messageParts(operation, Direction.OUT)));
                        }))
                .collect(Collectors.toList());
    }

    private static <T> List<T> orderBindings(List<T> endpointBindings, Stream<T> declaredBindings, Mode mode) {
        // Historical catalogs allocated operation IDs for each endpoint in order.
        return mode == Mode.HISTORICAL ? endpointBindings : Stream.concat(endpointBindings.stream(), declaredBindings).distinct().toList();
    }

    private static List<WsdlBodySchemas.Part> messageParts(AbstractPortTypeMessage exchange, BindingMessage bindingMessage) {
        Message message = exchange == null ? null : exchange.getMessage();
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
