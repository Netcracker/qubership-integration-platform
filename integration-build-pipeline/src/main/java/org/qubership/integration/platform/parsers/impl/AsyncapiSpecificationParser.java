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
import org.qubership.integration.platform.parsers.impl.AsyncApiServerResolver.ReferenceResolver;
import org.qubership.integration.platform.parsers.impl.AsyncApiServerResolver.ResolvedServers;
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

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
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
                return toSystemModel(readTree(references, mapper), AsyncApiServerResolver.firstProtocol(references));
            }
            ResolvedServers selection = AsyncApiServerResolver.resolveServers(references, protocol);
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
        return AsyncApiServerResolver.resolveServers(new ReferenceResolver(document, sourceName), serviceProtocol).protocol();
    }

    public static String canonicalProtocol(String protocol) {
        return AsyncApiServerResolver.canonicalProtocol(protocol);
    }

    public static String canonicalTransport(String protocol) {
        String canonical = canonicalProtocol(protocol);
        return "amqp".equals(canonical) || "kafka".equals(canonical) ? canonical.toUpperCase(Locale.ROOT) : null;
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
            resolveOperationChannels(references, resolved);
            AsyncapiV3Specification v3 = mapper.treeToValue(resolved, AsyncapiV3Specification.class);
            return v3Normalizer.normalize(v3);
        }
        return mapper.treeToValue(resolved, AsyncapiSpecification.class);
    }

    private static void resolveOperationChannels(ReferenceResolver references, ObjectNode resolved) {
        for (Map.Entry<String, JsonNode> entry : resolved.path("operations").properties()) {
            if (!(entry.getValue() instanceof ObjectNode operation)) {
                continue;
            }
            String path = "operations." + entry.getKey();
            resolveComponentChannel(references, resolved, operation, path);
            if (operation.has("reply")) {
                JsonNode reply = references.resolve(operation.get("reply"), path + ".reply").value().deepCopy();
                operation.set("reply", reply);
                resolveComponentChannel(references, resolved, reply, path + ".reply");
            }
        }
    }

    private static void resolveComponentChannel(ReferenceResolver references, ObjectNode document, JsonNode operation, String path) {
        JsonNode channel = operation.path("channel");
        String ref = channel.path("$ref").asText();
        if (!ref.startsWith("#/components/channels/")) {
            return;
        }
        JsonNode definition = references.resolve(channel, path + ".channel").value();
        ObjectNode channels = document.withObjectProperty("channels");
        String key = references.pointer(ref, path + ".channel").last().getMatchingProperty();
        String token = ref.substring("#/components/channels/".length());
        while (channels.has(key) && !channels.get(key).equals(definition)) {
            key = "_" + key;
            token = "_" + token;
        }
        channels.set(key, definition.deepCopy());
        String local = "#/channels/" + token;
        ((ObjectNode) channel).put("$ref", local);
        for (JsonNode message : operation.path("messages")) {
            String pointer = message.path("$ref").asText();
            if (pointer.startsWith(ref + "/messages/")) {
                ((ObjectNode) message).put("$ref", local + pointer.substring(ref.length()));
            }
        }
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
