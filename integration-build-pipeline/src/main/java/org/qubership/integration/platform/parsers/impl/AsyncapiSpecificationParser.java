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

import com.fasterxml.jackson.core.JsonPointer;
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
            String sourceName = source == null ? null : source.getName();
            ReferenceResolver references = new ReferenceResolver(rootNode, sourceName);
            if (libraryCall) {
                String firstProtocol = declaredServers(references).values().stream()
                        .map(SelectedServer::protocol).filter(value -> value != null)
                        .map(AsyncapiSpecificationParser::canonicalProtocol).findFirst().orElseGet(() -> resolveFallbackXProtocol(rootNode));
                return toSystemModel(readTree(references, mapper), firstProtocol);
            }
            ResolvedServers selection = resolveServers(references, protocol);
            String effectiveProtocol = protocol == null ? selection.protocol() : canonicalProtocol(protocol);
            return toSystemModel(readTree(references, mapper), effectiveProtocol, selection.servers().stream()
                    .map(server -> environment(server.name(), server.address())).toList());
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
        return resolveServers(new ReferenceResolver(document, sourceName), serviceProtocol).protocol();
    }

    private static String resolveFallbackXProtocol(JsonNode document) {
        if (document == null) {
            return null;
        }
        String xProtocol = document.path("info").path("x-protocol").textValue();
        return xProtocol != null && !xProtocol.isBlank() ? canonicalProtocol(xProtocol) : null;
    }

    private record ResolvedServers(String protocol, List<SelectedServer> servers) { }

    private record SelectedServer(String name, String protocol, String address) { }

    private static ResolvedServers resolveServers(ReferenceResolver references, String serviceProtocol) {
        JsonNode document = references.document();
        if (document == null) {
            return new ResolvedServers(null, List.of());
        }
        Map<String, SelectedServer> declared = declaredServers(references);
        Map<String, SelectedServer> restricted = new LinkedHashMap<>();
        boolean unrestricted = collectOperationServerRestrictions(references, declared, restricted);
        if (!restricted.isEmpty()) {
            Set<String> transports = restricted.values().stream().map(server -> canonicalProtocol(server.protocol()))
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            if (transports.size() > 1) {
                String subject = references.sourceName() == null
                        ? "The AsyncAPI specification" : "AsyncAPI definition \"" + references.sourceName() + "\"";
                String servers = restricted.values().stream()
                        .map(server -> "\"" + server.name() + "\" (" + canonicalProtocol(server.protocol()).toUpperCase(Locale.ROOT) + ")")
                        .collect(Collectors.joining(", "));
                throw new SpecificationParserException(
                        subject + " uses conflicting transport protocols on servers " + servers
                                + ". Use one transport protocol per API or split the specification.");
            }
            String protocol = transports.iterator().next();
            List<SelectedServer> eligible = new ArrayList<>();
            for (SelectedServer server : declared.values()) {
                if (restricted.containsKey(server.name()) || unrestricted && protocol.equals(canonicalProtocol(server.protocol()))) {
                    eligible.add(server);
                }
            }
            restricted.values().stream().filter(server -> !declared.containsKey(server.name())).forEach(eligible::add);
            return new ResolvedServers(protocol, eligible);
        }

        String hint = resolveFallbackXProtocol(document);
        List<SelectedServer> matching = filterServersByProtocol(declared.values(), canonicalProtocol(serviceProtocol));
        if (!matching.isEmpty()) {
            return new ResolvedServers(canonicalProtocol(serviceProtocol), matching);
        }
        if (references.isV3()) {
            matching = filterServersByProtocol(declared.values(), hint);
            if (!matching.isEmpty()) {
                return new ResolvedServers(hint, matching);
            }
        }
        String firstProtocol = declared.values().stream().map(SelectedServer::protocol).filter(value -> value != null)
                .findFirst().map(AsyncapiSpecificationParser::canonicalProtocol).orElse(null);
        return firstProtocol == null ? new ResolvedServers(hint, List.copyOf(declared.values()))
                : new ResolvedServers(firstProtocol, filterServersByProtocol(declared.values(), firstProtocol));
    }

    private static List<SelectedServer> filterServersByProtocol(Collection<SelectedServer> servers, String protocol) {
        return protocol == null ? List.of()
                : servers.stream().filter(server -> protocol.equals(canonicalProtocol(server.protocol()))).toList();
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

    private static Map<String, SelectedServer> declaredServers(ReferenceResolver references) {
        Map<String, SelectedServer> servers = new LinkedHashMap<>();
        if (references.document() != null) {
            for (var entry : references.document().path("servers").properties()) {
                String name = entry.getKey();
                JsonNode server = references.resolve(entry.getValue(), "servers." + name).value();
                servers.put(name, selectedServer(name, server, references.isV3()));
            }
        }
        return servers;
    }

    private static SelectedServer selectedServer(String name, JsonNode server, boolean v3) {
        String address = v3 ? server.path("host").asText("") + server.path("pathname").asText("") : server.path("url").textValue();
        String protocol = server.path("protocol").textValue();
        return new SelectedServer(name, protocol == null || protocol.isBlank() ? null : protocol, address);
    }

    private static boolean collectOperationServerRestrictions(
            ReferenceResolver references, Map<String, SelectedServer> declared, Map<String, SelectedServer> restricted) {
        boolean unrestricted = false;
        if (references.isV3()) {
            for (var entry : references.document().path("operations").properties()) {
                ResolvedNode operation = references.resolve(entry.getValue(), "operations." + entry.getKey());
                if (!operation.value().isObject()) {
                    continue;
                }
                ResolvedNode channel = references.resolve(operation.value().path("channel"), operation.path() + ".channel");
                unrestricted |= collectChannelServerRestrictions(references, channel, declared, restricted);
                ResolvedNode reply = references.resolve(operation.value().path("reply"), operation.path() + ".reply");
                if (reply.value().has("channel")) {
                    ResolvedNode replyChannel = references.resolve(reply.value().path("channel"), reply.path() + ".channel");
                    unrestricted |= collectChannelServerRestrictions(references, replyChannel, declared, restricted);
                }
            }
        } else {
            for (var entry : references.document().path("channels").properties()) {
                ResolvedNode channel = references.resolve(entry.getValue(), "channels." + entry.getKey());
                if (channel.value().has("publish") || channel.value().has("subscribe")) {
                    unrestricted |= collectChannelServerRestrictions(references, channel, declared, restricted);
                }
            }
        }
        return unrestricted;
    }

    private static boolean collectChannelServerRestrictions(
            ReferenceResolver references, ResolvedNode channel,
            Map<String, SelectedServer> declared, Map<String, SelectedServer> restricted) {
        if (!channel.value().isObject()) {
            return false;
        }
        JsonNode servers = channel.value().path("servers");
        if (!servers.isArray() || servers.isEmpty()) {
            return true;
        }
        for (int index = 0; index < servers.size(); index++) {
            JsonNode entry = servers.get(index);
            SelectedServer selected;
            if (entry.isTextual()) {
                selected = declared.get(entry.asText());
            } else if (entry.isObject()) {
                String field = channel.path() + ".servers[" + index + "]";
                String ref = entry.path("$ref").textValue();
                String key = ref == null ? "inline server" : ref;
                if (ref != null && ref.startsWith("#/servers/")) {
                    key = references.pointer(ref, field).tail().getMatchingProperty();
                }
                selected = selectedServer(key, references.resolve(entry, field).value(), references.isV3());
            } else {
                continue;
            }
            if (selected != null && selected.protocol() != null) {
                restricted.putIfAbsent(selected.name(), selected);
            }
        }
        return false;
    }

    private record ResolvedNode(JsonNode value, String path) { }

    private record ReferenceResolver(JsonNode document, String sourceName) {
        boolean isV3() {
            return document.path("asyncapi").asText().startsWith("3.");
        }

        JsonPointer pointer(String reference, String path) {
            try {
                String pointer = reference.substring(1);
                return JsonPointer.compile(URLDecoder.decode(pointer.replace("+", "%2B"), StandardCharsets.UTF_8));
            } catch (IllegalArgumentException error) {
                String source = sourceName == null ? "the AsyncAPI definition" : "\"" + sourceName + "\"";
                throw new SpecificationParserException("Invalid reference in " + source + " at \"" + path
                        + ".$ref\". Correct the percent escape in \"" + reference + "\" and retry.", error);
            }
        }

        ResolvedNode resolve(JsonNode node, String path) {
            JsonNode current = node;
            for (int depth = 0; current.isObject() && current.has("$ref") && depth < 16; depth++) {
                String ref = current.path("$ref").textValue();
                if (ref == null || !ref.startsWith("#/")) {
                    break;
                }
                JsonPointer pointer = pointer(ref, path);
                JsonNode target = document.at(pointer);
                if (target.isMissingNode()) {
                    break;
                }
                current = target;
                path = pointer.toString().substring(1).replace('/', '.');
            }
            return new ResolvedNode(current, path);
        }
    }

    /**
     * Reads a specification source, normalizing an AsyncAPI 3.0 document onto the 2.x model.
     */
    public AsyncapiSpecification read(String data) throws JsonProcessingException {
        ObjectMapper mapper = getMapper(data);
        return readTree(new ReferenceResolver(mapper.readTree(data), null), mapper);
    }

    private AsyncapiSpecification readTree(ReferenceResolver references, ObjectMapper mapper) throws JsonProcessingException {
        JsonNode rootNode = references.document();
        if (rootNode == null) {
            return null;
        }
        String version = rootNode.path("asyncapi").asText();
        if (!(rootNode instanceof ObjectNode original)) {
            return mapper.treeToValue(rootNode, AsyncapiSpecification.class);
        }
        ObjectNode resolved = original.deepCopy();
        resolveSection(references, resolved, "servers");
        if (AsyncApiVersion.detect(version) == AsyncApiVersion.V3) {
            resolveSection(references, resolved, "channels");
            resolveSection(references, resolved, "operations");
            if (resolved.get("operations") instanceof ObjectNode operations) {
                for (var entry : operations.properties()) {
                    if (entry.getValue() instanceof ObjectNode operation && operation.has("reply")) {
                        operation.set("reply", references.resolve(operation.get("reply"), "operations." + entry.getKey() + ".reply")
                                .value().deepCopy());
                    }
                }
            }
            AsyncapiV3Specification v3 = mapper.treeToValue(resolved, AsyncapiV3Specification.class);
            return v3Normalizer.normalize(v3);
        }
        return mapper.treeToValue(resolved, AsyncapiSpecification.class);
    }

    private static void resolveSection(ReferenceResolver references, ObjectNode resolved, String section) {
        if (resolved.get(section) instanceof ObjectNode values) {
            references.document().path(section).properties().forEach(entry ->
                    values.set(entry.getKey(), references.resolve(entry.getValue(), section + "." + entry.getKey()).value().deepCopy()));
        }
    }

    /**
     * Builds the system model from an already-read specification: the declared version and
     * description, the operations produced by the protocol-specific operation resolver for the
     * given protocol, and one environment per declared server.
     */
    public ParsedSystemModel toSystemModel(AsyncapiSpecification importedAsyncApi, String protocol) {
        Map<String, Server> servers = importedAsyncApi.getServers();
        List<ParsedEnvironment> environments = servers == null ? new ArrayList<>()
                : servers.entrySet().stream().map(entry -> environment(entry.getKey(), entry.getValue().getUrl()))
                        .collect(Collectors.toList());
        return toSystemModel(importedAsyncApi, protocol, environments);
    }

    private ParsedSystemModel toSystemModel(
            AsyncapiSpecification importedAsyncApi, String protocol, List<ParsedEnvironment> environments) {
        List<ParsedOperation> operations = separate(importedAsyncApi, protocol);
        return ParsedSystemModelImpl.builder()
                .version(importedAsyncApi.getInfo().getVersion())
                .description(importedAsyncApi.getInfo().getDescription())
                .operations(operations)
                .environments(environments)
                .build();
    }

    private static ParsedEnvironment environment(String name, String address) {
        return ParsedEnvironmentImpl.builder().name(name).address(address).build();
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
