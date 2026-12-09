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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.io.model.exportimport.ExportImportConstants;
import org.qubership.integration.platform.parsers.Parser;
import org.qubership.integration.platform.parsers.SpecificationParser;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.asyncapi.AsyncApiV3Normalizer;
import org.qubership.integration.platform.parsers.model.ParsedEnvironment;
import org.qubership.integration.platform.parsers.model.ParsedEnvironmentImpl;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedOperationImpl;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.parsers.model.ParsedSystemModelImpl;
import org.qubership.integration.platform.parsers.model.asyncapi.AsyncApiVersion;
import org.qubership.integration.platform.parsers.model.asyncapi.AsyncapiSpecification;
import org.qubership.integration.platform.parsers.model.asyncapi.Channel;
import org.qubership.integration.platform.parsers.model.asyncapi.OperationObject;
import org.qubership.integration.platform.parsers.model.asyncapi.Server;
import org.qubership.integration.platform.parsers.model.asyncapi.v3.AsyncapiV3Specification;
import org.qubership.integration.platform.parsers.resolvers.async.AsyncApiSpecificationResolver;
import org.qubership.integration.platform.parsers.resolvers.async.AsyncResolver;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.qubership.integration.platform.parsers.resolvers.async.AsyncConstants.AMQP_BINDING_CLASS;

/**
 * Parses an AsyncAPI specification into a persistence-free system model.
 *
 * <p>The parser reads the source, normalizes AsyncAPI 3.0 documents onto the 2.x model, and turns
 * each channel operation into a {@link ParsedOperation} through the protocol-specific operation
 * resolver for the specification's protocol. It also maps each declared server to a {@link ParsedEnvironment} on the
 * system model, leaving the persistence side effect to the catalog: the catalog reconciles those
 * environments against the owning system. {@link #read} and {@link #toSystemModel} also stand on
 * their own for callers that already hold the protocol.
 */
@Slf4j
@Parser("asyncapi")
public class AsyncapiSpecificationParser implements SpecificationParser {

    private final AsyncApiV3Normalizer v3Normalizer;
    private final ObjectMapper jsonMapper;
    private final ObjectMapper yamlMapper;

    private final Map<String, AsyncApiSpecificationResolver> specificationResolverMap = new HashMap<>();

    public AsyncapiSpecificationParser(
            AsyncApiV3Normalizer v3Normalizer,
            ObjectMapper jsonMapper,
            ObjectMapper yamlMapper,
            List<AsyncApiSpecificationResolver> resolvers
    ) {
        this.v3Normalizer = v3Normalizer;
        this.jsonMapper = jsonMapper;
        this.yamlMapper = yamlMapper;
        for (AsyncApiSpecificationResolver resolver : resolvers) {
            AsyncResolver resolverAnnotation = resolver.getClass().getAnnotation(AsyncResolver.class);
            if (resolverAnnotation != null) {
                this.specificationResolverMap.put(resolverAnnotation.value(), resolver);
            }
        }
    }

    /**
     * Parses the first supplied AsyncAPI source. The first server that declares a protocol selects
     * the protocol-specific operation resolver. If none does, the parser uses
     * {@code info.x-protocol}. The caller reconciles the server environments against the owning
     * system.
     *
     * @param groupId the id of the specification group the model will belong to; unused here
     * @param sources the specification sources; only the first is read
     * @param messageHandler receives human-readable warnings raised while parsing; unused here
     * @return the parsed system model
     * @throws SpecificationParserException if the source cannot be parsed
     */
    @Override
    public ParsedSystemModel parseSpecification(
            String groupId,
            Collection<SpecificationSource> sources,
            Consumer<String> messageHandler
    ) {
        SpecificationSource first = sources == null ? null : sources.stream().findFirst().orElse(null);
        return parseSource(first, null);
    }

    /**
     * Parses the selected root from a complete AsyncAPI source set using strict root selection.
     */
    public ParsedSystemModel parseSpecification(Collection<SpecificationSource> sources, String protocol) {
        return parseSource(selectRoot(sources), protocol);
    }

    public static SpecificationSource selectRoot(Collection<SpecificationSource> sources) {
        if (sources == null || sources.isEmpty()) {
            return null;
        }
        List<SpecificationSource> roots = sources.stream().filter(SpecificationSource::isMainSource).toList();
        if (roots.size() > 1) {
            throw new SpecificationParserException(ExportImportConstants.MULTIPLE_MAIN_SOURCES_ERROR_MESSAGE);
        }
        if (roots.size() == 1) {
            return roots.getFirst();
        }
        if (sources.size() > 1) {
            throw new SpecificationParserException(
                    "AsyncAPI specification has multiple sources and no root. Mark one source as the main source.");
        }
        return sources.iterator().next();
    }

    private ParsedSystemModel parseSource(SpecificationSource source, String protocol) {
        try {
            String specificationText = source == null ? "" : source.getSource();
            ObjectMapper mapper = getMapper(specificationText);
            JsonNode rootNode = mapper.readTree(specificationText);
            String resolvedProtocol = protocol == null ? resolveProtocol(rootNode) : protocol;
            AsyncapiSpecification importedAsyncApi = readTree(rootNode, mapper);
            return toSystemModel(importedAsyncApi, resolvedProtocol);
        } catch (SpecificationParserException e) {
            throw e;
        } catch (Exception e) {
            throw new SpecificationParserException(SPECIFICATION_FILE_PROCESSING_ERROR, e);
        }
    }

    public static String resolveProtocol(JsonNode document) {
        if (document == null) {
            return null;
        }
        String xProtocol = document.path("info").path("x-protocol").textValue();
        if (xProtocol != null && !xProtocol.isBlank()) {
            return xProtocol;
        }
        Map<String, String> serverProtocols = extractServerProtocols(document);
        if (serverProtocols.isEmpty()) {
            return null;
        }
        List<String> eligibleProtocols = collectEligibleOperationProtocols(document, serverProtocols);
        Collection<String> candidates = eligibleProtocols.isEmpty() ? serverProtocols.values() : eligibleProtocols;
        Map<String, String> byTransport = new LinkedHashMap<>();
        for (String candidate : candidates) {
            if (candidate == null || candidate.isBlank()) {
                continue;
            }
            String canonical = canonicalTransport(candidate);
            byTransport.putIfAbsent(canonical != null ? canonical : candidate.trim().toLowerCase(Locale.ROOT), candidate);
        }
        if (byTransport.size() > 1) {
            throw new SpecificationParserException(
                    "AsyncAPI specification references servers with conflicting transport protocols ("
                            + String.join(", ", byTransport.values())
                            + "). Use one transport protocol per API or split the specification.");
        }
        return byTransport.isEmpty() ? null : byTransport.values().iterator().next();
    }

    public static String canonicalTransport(String protocol) {
        if (protocol == null) {
            return null;
        }
        return switch (protocol.trim().toLowerCase(Locale.ROOT)) {
            case "amqp", "amqps", "rabbit", "rabbitmq" -> "AMQP";
            case "kafka", "kafka-secure", "kafka-streams" -> "KAFKA";
            default -> null;
        };
    }

    private static Map<String, String> extractServerProtocols(JsonNode document) {
        Map<String, String> serverProtocols = new LinkedHashMap<>();
        JsonNode servers = document.path("servers");
        if (!servers.isObject()) {
            return serverProtocols;
        }
        for (Map.Entry<String, JsonNode> entry : servers.properties()) {
            JsonNode serverNode = resolveLocalRef(document, entry.getValue());
            String protocol = serverNode == null ? null : serverNode.path("protocol").textValue();
            if (protocol != null && !protocol.isBlank()) {
                serverProtocols.put(entry.getKey(), protocol);
            }
        }
        return serverProtocols;
    }

    private static List<String> collectEligibleOperationProtocols(
            JsonNode document, Map<String, String> serverProtocols) {
        List<String> eligible = new ArrayList<>();
        String version = document.path("asyncapi").asText("");
        if (version.startsWith("3.")) {
            JsonNode operations = document.path("operations");
            if (operations.isObject() && !operations.isEmpty()) {
                for (JsonNode operation : operations) {
                    JsonNode resolvedOperation = resolveLocalRef(document, operation);
                    if (resolvedOperation == null || !resolvedOperation.isObject()) {
                        continue;
                    }
                    JsonNode channelNode = resolveLocalRef(document, resolvedOperation.path("channel"));
                    collectChannelServerProtocols(document, channelNode, serverProtocols, eligible);
                }
            }
            return eligible;
        }
        JsonNode channels = document.path("channels");
        if (channels.isObject()) {
            for (JsonNode channel : channels) {
                JsonNode resolvedChannel = resolveLocalRef(document, channel);
                if (resolvedChannel == null || !resolvedChannel.isObject()) {
                    continue;
                }
                if (resolvedChannel.has("publish") || resolvedChannel.has("subscribe")) {
                    collectChannelServerProtocols(document, resolvedChannel, serverProtocols, eligible);
                }
            }
        }
        return eligible;
    }

    private static void collectChannelServerProtocols(
            JsonNode document,
            JsonNode channelNode,
            Map<String, String> serverProtocols,
            List<String> eligible) {
        if (channelNode == null || !channelNode.isObject()) {
            return;
        }
        JsonNode channelServers = channelNode.path("servers");
        if (!channelServers.isArray() || channelServers.isEmpty()) {
            eligible.addAll(serverProtocols.values());
            return;
        }
        for (JsonNode serverRef : channelServers) {
            if (serverRef.isTextual()) {
                String protocol = serverProtocols.get(serverRef.asText());
                if (protocol != null) {
                    eligible.add(protocol);
                }
            } else if (serverRef.isObject()) {
                JsonNode resolvedServer = resolveLocalRef(document, serverRef);
                String protocol = resolvedServer == null ? null : resolvedServer.path("protocol").textValue();
                if (protocol != null && !protocol.isBlank()) {
                    eligible.add(protocol);
                }
            }
        }
    }

    private static JsonNode resolveLocalRef(JsonNode document, JsonNode node) {
        JsonNode current = node;
        int depth = 0;
        while (current != null && current.isObject() && current.has("$ref") && depth < 16) {
            String ref = current.path("$ref").textValue();
            if (ref == null || !ref.startsWith("#/")) {
                return current;
            }
            JsonNode target = document.at(ref.substring(1));
            if (target.isMissingNode() && ref.indexOf('%') >= 0) {
                target = document.at(URLDecoder.decode(ref.substring(1), StandardCharsets.UTF_8));
            }
            if (target.isMissingNode()) {
                return current;
            }
            current = target;
            depth++;
        }
        return current;
    }

    /**
     * Reads a specification source, normalizing an AsyncAPI 3.0 document onto the 2.x model.
     */
    public AsyncapiSpecification read(String data) throws JsonProcessingException {
        ObjectMapper mapper = getMapper(data);
        return readTree(mapper.readTree(data), mapper);
    }

    private AsyncapiSpecification readTree(JsonNode rootNode, ObjectMapper mapper) throws JsonProcessingException {
        if (rootNode == null) {
            return null;
        }
        String version = rootNode.path("asyncapi").asText();
        if (AsyncApiVersion.detect(version) == AsyncApiVersion.V3) {
            AsyncapiV3Specification v3 = mapper.treeToValue(rootNode, AsyncapiV3Specification.class);
            return v3Normalizer.normalize(v3);
        }
        return mapper.treeToValue(rootNode, AsyncapiSpecification.class);
    }

    /**
     * Builds the system model from an already-read specification: the declared version and
     * description, the operations produced by the protocol-specific operation resolver for the
     * given protocol, and one environment per declared server.
     */
    public ParsedSystemModel toSystemModel(AsyncapiSpecification importedAsyncApi, String protocol) {
        List<ParsedOperation> operations = separate(importedAsyncApi, protocol);
        return ParsedSystemModelImpl.builder()
                .version(importedAsyncApi.getInfo().getVersion())
                .description(importedAsyncApi.getInfo().getDescription())
                .operations(operations)
                .environments(toParsedEnvironments(importedAsyncApi.getServers()))
                .build();
    }

    private List<ParsedEnvironment> toParsedEnvironments(Map<String, Server> servers) {
        if (servers == null) {
            return new ArrayList<>();
        }
        return servers.entrySet().stream()
                .map(entry -> (ParsedEnvironment) ParsedEnvironmentImpl.builder()
                        .name(entry.getKey())
                        .address(entry.getValue().getUrl())
                        .build())
                .collect(Collectors.toList());
    }

    private ObjectMapper getMapper(String data) {
        return data.trim().startsWith("{") ? jsonMapper : yamlMapper;
    }

    AsyncApiSpecificationResolver resolveSpecificationResolver(String protocol) {
        if (protocol == null) {
            throw unsupportedBindingException("Cannot parse AsyncAPI specification: system protocol is not set.");
        }
        AsyncApiSpecificationResolver resolver = specificationResolverMap.get(protocol);
        if (resolver == null) {
            throw unsupportedBindingException(
                    "AsyncAPI parsing is not supported for protocol '" + protocol + "'.");
        }
        return resolver;
    }

    private SpecificationParserException unsupportedBindingException(String reason) {
        String supported = specificationResolverMap.keySet().stream()
                .sorted()
                .collect(Collectors.joining(", "));
        return new SpecificationParserException(
                reason + " Supported AsyncAPI bindings: " + supported + ".");
    }

    private List<ParsedOperation> separate(AsyncapiSpecification importedAsyncApi, String protocol) {
        List<ParsedOperation> operations = new ArrayList<>();

        AsyncApiSpecificationResolver specificationResolver = resolveSpecificationResolver(protocol);

        Map<String, Channel> channels = importedAsyncApi.getChannels();
        if (channels == null || channels.isEmpty()) {
            return operations;
        }
        channels.forEach((channelName, channel) -> {
            List<OperationObject> operationObjects = specificationResolver.getOperationObjects(channel);

            for (OperationObject operationObject : operationObjects) {
                if (AMQP_BINDING_CLASS.equals(protocol)) {
                    operationObject.setOperationId(channelName);
                }

                JsonNode specification = specificationResolver.getSpecificationJsonNode(channelName, channel, operationObject);
                ParsedOperation operation = ParsedOperationImpl.builder()
                        .path(channelName)
                        .method(specificationResolver.getMethod(channel, operationObject))
                        .name(operationObject.getOperationId())
                        .specification(specification)
                        .build();
                specificationResolver.setUpOperationMessages(operation, operationObject, importedAsyncApi.getComponents());
                operations.add(operation);
            }
        });
        return operations;
    }
}
