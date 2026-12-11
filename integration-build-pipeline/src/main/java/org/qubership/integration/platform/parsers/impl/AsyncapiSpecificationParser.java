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
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.qubership.integration.platform.parsers.resolvers.async.AsyncConstants.AMQP_BINDING_CLASS;

/**
 * Parses an AsyncAPI specification into a persistence-free system model.
 *
 * <p>The parser reads the source, normalizes AsyncAPI 3.0 documents onto the 2.x model, and turns
 * each channel operation into a {@link ParsedOperation} through the protocol-specific operation
 * resolver. The first-source overload returns all declared server environments. The source-set
 * overload returns the environments available to the imported channels on the selected transport.
 * The catalog reconciles those environments with the owning system.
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
     * Parses the first source and returns all declared server environments.
     * The first declared server protocol selects the operation resolver. If no server declares
     * a protocol, {@code info.x-protocol} selects the resolver.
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
        return parseSource(first, null, true);
    }

    /**
     * Parses the root and returns the server environments available to the imported channels on
     * the selected transport.
     *
     * @param sources the source set, with exactly one marked root when it contains multiple sources
     * @param protocol the owning service protocol, or {@code null} to select it from the document
     * @return the parsed operations and eligible environments
     * @throws SpecificationParserException if the root cannot be selected or parsed
     */
    public ParsedSystemModel parseSpecification(Collection<SpecificationSource> sources, String protocol) {
        return parseSource(selectRoot(sources), protocol, false);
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

    private ParsedSystemModel parseSource(SpecificationSource source, String protocol, boolean libraryCall) {
        try {
            String specificationText = source == null ? "" : source.getSource();
            ObjectMapper mapper = getMapper(specificationText);
            JsonNode rootNode = mapper.readTree(specificationText);
            AsyncapiSpecification importedAsyncApi = readTree(rootNode, mapper);
            if (libraryCall) {
                String firstProtocol = extractServerProtocols(rootNode).values().stream().findFirst()
                        .map(AsyncapiSpecificationParser::canonicalProtocol).orElseGet(() -> resolveFallbackXProtocol(rootNode));
                return toSystemModel(importedAsyncApi, firstProtocol);
            }
            ResolvedServers selection = resolveServers(rootNode, protocol, source == null ? null : source.getName());
            String effectiveProtocol = protocol == null ? selection.protocol() : canonicalProtocol(protocol);
            return toSystemModel(importedAsyncApi, effectiveProtocol, selection.eligibleServerNames());
        } catch (SpecificationParserException e) {
            throw e;
        } catch (Exception e) {
            throw new SpecificationParserException(SPECIFICATION_FILE_PROCESSING_ERROR, e);
        }
    }

    public static String resolveProtocol(JsonNode document) {
        return resolveProtocol(document, null);
    }

    public static String resolveProtocol(JsonNode document, String serviceProtocol) {
        return resolveProtocol(document, serviceProtocol, null);
    }

    public static String resolveProtocol(JsonNode document, String serviceProtocol, String sourceName) {
        return resolveServers(document, serviceProtocol, sourceName).protocol();
    }

    private static String resolveFallbackXProtocol(JsonNode document) {
        if (document == null) {
            return null;
        }
        String xProtocol = document.path("info").path("x-protocol").textValue();
        return xProtocol != null && !xProtocol.isBlank() ? canonicalProtocol(xProtocol) : null;
    }

    private record ResolvedServers(String protocol, Set<String> eligibleServerNames) { }

    private record ServerProtocol(String name, String protocol) { }

    private static ResolvedServers resolveServers(JsonNode document, String serviceProtocol, String sourceName) {
        if (document == null) {
            return new ResolvedServers(null, Set.of());
        }
        Map<String, String> serverProtocols = extractServerProtocols(document);
        String expected = canonicalProtocol(serviceProtocol);
        String hint = resolveFallbackXProtocol(document);
        Set<String> restrictedServerNames = new LinkedHashSet<>();
        Set<ServerProtocol> restrictedProtocols = new LinkedHashSet<>();
        boolean unrestricted = collectOperationServerRestrictions(
                document, serverProtocols, restrictedServerNames, restrictedProtocols);
        if (!restrictedProtocols.isEmpty()) {
            Set<String> transports = restrictedProtocols.stream().map(server -> canonicalProtocol(server.protocol()))
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            if (transports.size() > 1) {
                String subject = sourceName == null ? "The AsyncAPI specification" : "AsyncAPI definition \"" + sourceName + "\"";
                String servers = restrictedProtocols.stream()
                        .map(server -> "\"" + server.name() + "\" (" + canonicalProtocol(server.protocol()).toUpperCase(Locale.ROOT) + ")")
                        .collect(Collectors.joining(", "));
                throw new SpecificationParserException(
                        subject + " uses conflicting transport protocols on servers " + servers
                                + ". Use one transport protocol per API or split the specification.");
            }
            String selectedProtocol = transports.iterator().next();
            Set<String> eligible = unrestricted
                    ? filterServersByProtocol(serverProtocols, selectedProtocol) : restrictedServerNames;
            return new ResolvedServers(selectedProtocol, eligible);
        }
        if (serverProtocols.isEmpty()) {
            return new ResolvedServers(hint, Set.of());
        }
        Set<String> matching = filterServersByProtocol(serverProtocols, expected);
        if (!matching.isEmpty()) {
            return new ResolvedServers(expected, matching);
        }
        if (document.path("asyncapi").asText().startsWith("3.")) {
            matching = filterServersByProtocol(serverProtocols, hint);
            if (!matching.isEmpty()) {
                return new ResolvedServers(hint, matching);
            }
        }
        String firstProtocol = canonicalProtocol(serverProtocols.values().iterator().next());
        return new ResolvedServers(firstProtocol, filterServersByProtocol(serverProtocols, firstProtocol));
    }

    private static Set<String> filterServersByProtocol(Map<String, String> serverProtocols, String selectedProtocol) {
        if (selectedProtocol == null) {
            return Set.of();
        }
        String selectedTransport = canonicalTransport(selectedProtocol);
        Set<String> matching = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : serverProtocols.entrySet()) {
            String entryTransport = canonicalTransport(entry.getValue());
            if (selectedTransport != null
                    ? selectedTransport.equals(entryTransport)
                    : selectedProtocol.equals(canonicalProtocol(entry.getValue()))) {
                matching.add(entry.getKey());
            }
        }
        return matching;
    }

    public static String canonicalProtocol(String protocol) {
        if (protocol == null || protocol.isBlank()) {
            return null;
        }
        String normalized = protocol.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "amqp", "amqps", "rabbit", "rabbitmq" -> "amqp";
            case "kafka", "kafka-secure", "kafka-streams" -> "kafka";
            default -> normalized;
        };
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

    private static boolean collectOperationServerRestrictions(
            JsonNode document,
            Map<String, String> serverProtocols,
            Set<String> restrictedServerNames,
            Set<ServerProtocol> restrictedProtocols) {
        boolean unrestricted = false;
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
                    unrestricted |= collectChannelServerRestrictions(
                            document, channelNode, serverProtocols, restrictedServerNames, restrictedProtocols);
                    JsonNode replyNode = resolveLocalRef(document, resolvedOperation.path("reply"));
                    if (replyNode != null && replyNode.isObject() && replyNode.has("channel")) {
                        JsonNode replyChannelNode = resolveLocalRef(document, replyNode.path("channel"));
                        unrestricted |= collectChannelServerRestrictions(
                                document, replyChannelNode, serverProtocols, restrictedServerNames, restrictedProtocols);
                    }
                }
            }
            return unrestricted;
        }
        JsonNode channels = document.path("channels");
        if (channels.isObject()) {
            for (JsonNode channel : channels) {
                JsonNode resolvedChannel = resolveLocalRef(document, channel);
                if (resolvedChannel == null || !resolvedChannel.isObject()) {
                    continue;
                }
                if (resolvedChannel.has("publish") || resolvedChannel.has("subscribe")) {
                    unrestricted |= collectChannelServerRestrictions(
                            document, resolvedChannel, serverProtocols, restrictedServerNames, restrictedProtocols);
                }
            }
        }
        return unrestricted;
    }

    private static boolean collectChannelServerRestrictions(
            JsonNode document,
            JsonNode channelNode,
            Map<String, String> serverProtocols,
            Set<String> restrictedServerNames,
            Set<ServerProtocol> restrictedProtocols) {
        if (channelNode == null || !channelNode.isObject()) {
            return false;
        }
        JsonNode channelServers = channelNode.path("servers");
        if (!channelServers.isArray() || channelServers.isEmpty()) {
            return true;
        }
        for (JsonNode serverRef : channelServers) {
            if (serverRef.isTextual()) {
                String serverName = serverRef.asText();
                String protocol = serverProtocols.get(serverName);
                if (protocol != null) {
                    restrictedServerNames.add(serverName);
                    restrictedProtocols.add(new ServerProtocol(serverName, protocol));
                }
            } else if (serverRef.isObject()) {
                String ref = serverRef.path("$ref").textValue();
                String serverName = ref == null ? "inline server" : ref;
                if (ref != null && ref.startsWith("#/servers/")) {
                    serverName = ref.substring("#/servers/".length());
                    if (serverName.indexOf('%') >= 0) {
                        serverName = URLDecoder.decode(serverName, StandardCharsets.UTF_8);
                    }
                    serverName = serverName.replace("~1", "/").replace("~0", "~");
                    if (serverProtocols.containsKey(serverName)) {
                        restrictedServerNames.add(serverName);
                    }
                }
                JsonNode resolvedServer = resolveLocalRef(document, serverRef);
                String protocol = resolvedServer == null ? null : resolvedServer.path("protocol").textValue();
                if (protocol != null && !protocol.isBlank()) {
                    restrictedProtocols.add(new ServerProtocol(serverName, protocol));
                }
            }
        }
        return false;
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
        if (!(rootNode instanceof ObjectNode original)) {
            return mapper.treeToValue(rootNode, AsyncapiSpecification.class);
        }
        ObjectNode resolved = original.deepCopy();
        resolveSection(original, resolved, "servers");
        if (AsyncApiVersion.detect(version) == AsyncApiVersion.V3) {
            resolveSection(original, resolved, "channels");
            resolveSection(original, resolved, "operations");
            if (resolved.get("operations") instanceof ObjectNode operations) {
                for (JsonNode candidate : operations) {
                    if (candidate instanceof ObjectNode operation && operation.has("reply")) {
                        operation.set("reply", resolveLocalRef(original, operation.get("reply")).deepCopy());
                    }
                }
            }
            AsyncapiV3Specification v3 = mapper.treeToValue(resolved, AsyncapiV3Specification.class);
            return v3Normalizer.normalize(v3);
        }
        return mapper.treeToValue(resolved, AsyncapiSpecification.class);
    }

    private static void resolveSection(ObjectNode original, ObjectNode resolved, String section) {
        if (resolved.get(section) instanceof ObjectNode values) {
            original.path(section).properties().forEach(entry ->
                    values.set(entry.getKey(), resolveLocalRef(original, entry.getValue()).deepCopy()));
        }
    }

    /**
     * Builds the system model from an already-read specification: the declared version and
     * description, the operations produced by the protocol-specific operation resolver for the
     * given protocol, and one environment per declared server.
     */
    public ParsedSystemModel toSystemModel(AsyncapiSpecification importedAsyncApi, String protocol) {
        return toSystemModel(importedAsyncApi, protocol, null);
    }

    private ParsedSystemModel toSystemModel(
            AsyncapiSpecification importedAsyncApi, String protocol, Set<String> eligibleServerNames) {
        List<ParsedOperation> operations = separate(importedAsyncApi, protocol);
        return ParsedSystemModelImpl.builder()
                .version(importedAsyncApi.getInfo().getVersion())
                .description(importedAsyncApi.getInfo().getDescription())
                .operations(operations)
                .environments(toParsedEnvironments(importedAsyncApi.getServers(), eligibleServerNames))
                .build();
    }

    private List<ParsedEnvironment> toParsedEnvironments(
            Map<String, Server> servers, Set<String> eligibleServerNames) {
        if (servers == null) {
            return new ArrayList<>();
        }
        return servers.entrySet().stream()
                .filter(entry -> eligibleServerNames == null || eligibleServerNames.isEmpty()
                        || eligibleServerNames.contains(entry.getKey()))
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
        AsyncApiSpecificationResolver resolver = specificationResolverMap.get(canonicalProtocol(protocol));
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

        String canonical = canonicalProtocol(protocol);
        AsyncApiSpecificationResolver specificationResolver = resolveSpecificationResolver(protocol);

        Map<String, Channel> channels = importedAsyncApi.getChannels();
        if (channels == null || channels.isEmpty()) {
            return operations;
        }
        channels.forEach((channelName, channel) -> {
            List<OperationObject> operationObjects = specificationResolver.getOperationObjects(channel);

            for (OperationObject operationObject : operationObjects) {
                if (AMQP_BINDING_CLASS.equals(canonical)) {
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
