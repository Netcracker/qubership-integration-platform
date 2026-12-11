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

package org.qubership.integration.platform.parsers.asyncapi;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.model.asyncapi.*;
import org.qubership.integration.platform.parsers.model.asyncapi.components.Components;
import org.qubership.integration.platform.parsers.model.asyncapi.v3.*;

import java.net.URI;
import java.util.*;

/**
 * Converts an AsyncAPI 3.0 document into the 2.x model the resolvers consume.
 *
 * <p>The AsyncAPI 3.0 structure separates operations from channels and replaces the
 * {@code publish}/{@code subscribe} keywords with {@code send}/{@code receive} actions. This
 * normalizer maps operations back onto their channels, resolves inline and referenced messages, and
 * expands reply operations into their own channel entries so the downstream resolvers see a single
 * 2.x shape regardless of the source version.
 */
@Slf4j
public class AsyncApiV3Normalizer {

    private static final String CHANNELS_REF_PREFIX = "#/channels/";
    private static final String COMPONENTS_MESSAGES_PREFIX = "#/components/messages/";
    private static final String COMPONENTS_SCHEMAS_PREFIX = "#/components/schemas/";
    private static final String MESSAGES_SEGMENT = "/messages/";
    private static final String ACTION_SEND = MethodType.SEND.getMethodName();
    private static final String ACTION_RECEIVE = MethodType.RECEIVE.getMethodName();
    private static final List<String> SCHEMA_FORMAT_PREFIXES = List.of("application/vnd.aai.asyncapi", "application/schema+");
    // Draft-07 keywords whose value is a map of names to schemas, a schema or a list of them, and a list of schemas.
    private static final Set<String> SCHEMA_MAPS = Set.of("properties", "patternProperties", "definitions", "dependencies");
    private static final Set<String> SCHEMA_VALUES = Set.of("additionalProperties", "items", "additionalItems", "contains",
            "propertyNames", "not", "if", "then", "else");
    private static final Set<String> SCHEMA_LISTS = Set.of("allOf", "anyOf", "oneOf");
    private static final TypeReference<Map<String, Object>> SCHEMA_TYPE = new TypeReference<>() {};

    private final ObjectMapper objectMapper;

    public AsyncApiV3Normalizer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public AsyncapiSpecification normalize(AsyncapiV3Specification v3) {
        unwrapMultiFormatSchemas(v3);

        AsyncapiSpecification v2 = new AsyncapiSpecification();
        v2.setInfo(normalizeInfo(v3.getInfo()));
        v2.setServers(normalizeServers(v3.getServers()));
        v2.setComponents(normalizeComponents(v3.getComponents()));

        Map<String, V3Channel> v3Channels = v3.getChannels();
        Map<String, Channel> v2Channels = new LinkedHashMap<>();
        Set<OperationObject> declaredOperations = new HashSet<>();

        if (v3.getOperations() != null && v3Channels != null) {
            for (Map.Entry<String, V3Operation> entry : v3.getOperations().entrySet()) {
                V3Operation v3Op = entry.getValue();
                String channelKey = resolveChannelKey(v3Op);
                if (channelKey == null) {
                    log.warn("Operation '{}' has no channel reference, skipping", entry.getKey());
                    continue;
                }

                V3Channel v3Channel = v3Channels.get(channelKey);
                if (v3Channel == null) {
                    log.warn("Channel '{}' not found for operation '{}'", channelKey, entry.getKey());
                    continue;
                }

                validateAction(entry.getKey(), v3Op.getAction());

                String v2ChannelPath = v3Channel.getAddress() != null ? v3Channel.getAddress() : channelKey;

                Channel v2Channel = v2Channels.computeIfAbsent(v2ChannelPath, k -> {
                    Channel ch = new Channel();
                    ch.setDescription(v3Channel.getDescription());
                    ch.setParameters(v3Channel.getParameters());
                    ch.setBindings(v3Channel.getBindings());
                    return ch;
                });

                OperationObject v2Op = convertOperation(entry.getKey(), v3Op, v3Channel, v3Channels);
                v2Op.setAction(v3Op.getAction());
                declaredOperations.add(v2Op);

                if (ACTION_SEND.equals(v3Op.getAction())) {
                    v2Channel.setPublish(v2Op);
                } else {
                    v2Channel.setSubscribe(v2Op);
                }

                normalizeReplyOperation(entry.getKey(), v3Op, v3, v2Channels, declaredOperations);
            }
        }

        v2.setChannels(v2Channels);
        return v2;
    }

    // A reference into an unwrapped schema, such as #/components/schemas/Order/schema, is rewritten to the path the
    // schema has after unwrapping, #/components/schemas/Order.
    private void unwrapMultiFormatSchemas(AsyncapiV3Specification v3) {
        Map<String, String> movedRefs = new LinkedHashMap<>();
        if (v3.getChannels() != null) {
            v3.getChannels().forEach((key, channel) -> {
                if (channel != null) {
                    unwrapMultiFormatPayloads(channel.getMessages(), CHANNELS_REF_PREFIX + key + MESSAGES_SEGMENT, movedRefs);
                }
            });
        }
        if (v3.getComponents() != null) {
            unwrapMultiFormatPayloads(v3.getComponents().get("messages"), COMPONENTS_MESSAGES_PREFIX, movedRefs);
            if (v3.getComponents().get("schemas") instanceof Map<?, ?> schemas) {
                for (String name : asStringObjectMap(schemas).keySet()) {
                    if (unwrap(schemas, name)) {
                        movedRefs.put(COMPONENTS_SCHEMAS_PREFIX + name + "/schema", COMPONENTS_SCHEMAS_PREFIX + name);
                    }
                }
            }
        }
        if (v3.getChannels() != null) {
            v3.getChannels().values().forEach(channel -> rewriteMessageRefs(channel == null ? null : channel.getMessages(), movedRefs));
        }
        if (v3.getComponents() != null) {
            rewriteMessageRefs(v3.getComponents().get("messages"), movedRefs);
            if (v3.getComponents().get("schemas") instanceof Map<?, ?> schemas) {
                schemas.values().forEach(schema -> rewriteSchemaRefs(schema, movedRefs));
            }
        }
    }

    private void unwrapMultiFormatPayloads(Object messages, String refPrefix, Map<String, String> movedRefs) {
        if (messages instanceof Map<?, ?> messageMap) {
            asStringObjectMap(messageMap).forEach((name, message) -> {
                if (message instanceof Map<?, ?> msgMap && unwrap(msgMap, "payload")) {
                    movedRefs.put(refPrefix + name + "/payload/schema", refPrefix + name + "/payload");
                }
            });
        }
    }

    private boolean unwrap(Map<?, ?> owner, String key) {
        Object value = owner.get(key);
        Object schema = fromMultiFormat(value);
        if (schema == value) {
            return false;
        }
        asStringObjectMap(owner).put(key, schema);
        return true;
    }

    private void rewriteMessageRefs(Object messages, Map<String, String> movedRefs) {
        if (messages instanceof Map<?, ?> messageMap) {
            for (Object message : messageMap.values()) {
                if (message instanceof Map<?, ?> msgMap) {
                    rewriteSchemaRefs(msgMap.get("payload"), movedRefs);
                }
            }
        }
    }

    // Only positions that hold a schema are followed, so data such as const values, examples, and x- extensions
    // stays as written.
    private void rewriteSchemaRefs(Object schema, Map<String, String> movedRefs) {
        if (!(schema instanceof Map<?, ?> map)) {
            return;
        }
        if (map.get("$ref") instanceof String ref) {
            movedRefs.forEach((from, to) -> {
                if (ref.equals(from) || ref.startsWith(from + "/")) {
                    asStringObjectMap(map).put("$ref", to + ref.substring(from.length()));
                }
            });
        }
        map.forEach((keyword, value) -> {
            if (SCHEMA_MAPS.contains(keyword) && value instanceof Map<?, ?> named) {
                named.values().forEach(each -> rewriteSchemaRefs(each, movedRefs));
            } else if ((SCHEMA_LISTS.contains(keyword) || SCHEMA_VALUES.contains(keyword)) && value instanceof List<?> list) {
                list.forEach(each -> rewriteSchemaRefs(each, movedRefs));
            } else if (SCHEMA_VALUES.contains(keyword)) {
                rewriteSchemaRefs(value, movedRefs);
            }
        });
    }

    // A multi-format schema in an AsyncAPI or JSON Schema format becomes the schema object it holds, and one in any
    // other format, such as Avro, becomes an empty schema, because the catalog reads no other format.
    private Object fromMultiFormat(Object schema) {
        if (!(schema instanceof Map<?, ?> multiFormat)
                || !(multiFormat.get("schemaFormat") instanceof String schemaFormat)
                || !multiFormat.containsKey("schema")) {
            return schema;
        }
        boolean known = SCHEMA_FORMAT_PREFIXES.stream().anyMatch(schemaFormat::startsWith);
        return known && multiFormat.get("schema") instanceof Map<?, ?> inner ? inner : new LinkedHashMap<>();
    }

    private Info normalizeInfo(Info v3Info) {
        return v3Info != null ? v3Info : new Info();
    }

    private Map<String, Server> normalizeServers(Map<String, V3Server> v3Servers) {
        if (v3Servers == null || v3Servers.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Server> servers = new LinkedHashMap<>();
        for (Map.Entry<String, V3Server> entry : v3Servers.entrySet()) {
            V3Server v3Server = entry.getValue();
            Server server = new Server(
                    v3Server.toUrl(),
                    v3Server.getProtocol(),
                    v3Server.getMaasInstanceId()
            );
            servers.put(entry.getKey(), server);
        }
        return servers;
    }

    private Components normalizeComponents(Map<String, Object> v3Components) {
        if (v3Components == null || v3Components.isEmpty()) {
            return new Components();
        }
        return objectMapper.convertValue(v3Components, Components.class);
    }

    private void validateAction(String operationKey, String action) {
        if (ACTION_SEND.equals(action) || ACTION_RECEIVE.equals(action)) {
            return;
        }
        if (action == null) {
            throw new SpecificationParserException(
                    "AsyncAPI 3.0 operation '" + operationKey
                            + "' is missing required 'action' field. Allowed values: 'send', 'receive'.");
        }
        throw new SpecificationParserException(
                "AsyncAPI 3.0 operation '" + operationKey + "' has invalid action '" + action
                        + "'. Allowed values: 'send', 'receive'."
                        + " The v2.x keywords 'publish'/'subscribe' are not valid in v3.0.");
    }

    private String resolveChannelKey(V3Operation v3Op) {
        if (v3Op.getChannel() == null || v3Op.getChannel().getRef() == null) {
            return null;
        }
        return resolveRefToKey(v3Op.getChannel().getRef());
    }

    private OperationObject convertOperation(String operationKey, V3Operation v3Op,
                                             V3Channel v3Channel,
                                             Map<String, V3Channel> v3Channels) {
        OperationObject v2Op = new OperationObject();
        v2Op.setSummary(v3Op.getSummary());
        v2Op.setOperationId(v3Op.getOperationId() != null ? v3Op.getOperationId() : operationKey);
        v2Op.setMaasClassifierName(v3Op.getMaasClassifierName() != null
                ? v3Op.getMaasClassifierName() : v3Channel.getMaasClassifierName());
        v2Op.setMessage(convertMessages(v3Op, v3Channel, v3Channels));
        return v2Op;
    }

    private Message convertMessages(V3Operation v3Op, V3Channel v3Channel,
                                    Map<String, V3Channel> v3Channels) {
        List<Map<String, Object>> opMessages = v3Op.getMessages();
        if (opMessages != null && !opMessages.isEmpty()) {
            return convertMessageList(opMessages, v3Channels);
        }
        if (v3Channel.getMessages() != null && !v3Channel.getMessages().isEmpty()) {
            return convertChannelMessages(v3Channel.getMessages());
        }
        return null;
    }

    private Message convertMessageList(List<Map<String, Object>> messageList,
                                       Map<String, V3Channel> v3Channels) {
        if (messageList.size() == 1) {
            return convertSingleMessageEntry(messageList.get(0), v3Channels);
        }
        Message message = new Message();
        List<Map<String, Object>> oneOf = new ArrayList<>();
        for (Map<String, Object> msg : messageList) {
            oneOf.add(resolveMessageRef(msg, v3Channels));
        }
        message.setOneOf(oneOf);
        return message;
    }

    private Message convertChannelMessages(Map<String, Object> channelMessages) {
        if (channelMessages.size() == 1) {
            Map.Entry<String, Object> entry = channelMessages.entrySet().iterator().next();
            return convertChannelMessageEntry(entry.getKey(), entry.getValue());
        }
        Message message = new Message();
        List<Map<String, Object>> oneOf = new ArrayList<>();
        for (Map.Entry<String, Object> entry : channelMessages.entrySet()) {
            oneOf.add(channelMessageToMap(entry.getKey(), entry.getValue()));
        }
        message.setOneOf(oneOf);
        return message;
    }

    private Message convertSingleMessageEntry(Map<String, Object> msgMap,
                                              Map<String, V3Channel> v3Channels) {
        if (msgMap.containsKey("$ref")) {
            String ref = (String) msgMap.get("$ref");
            Message resolved = tryResolveChannelMessageRef(ref, v3Channels);
            if (resolved != null) {
                return resolved;
            }
            Message message = new Message();
            message.set$ref(convertComponentRef(ref));
            return message;
        }
        return buildMessageFromMap(msgMap, (String) msgMap.get("name"));
    }

    private Message convertChannelMessageEntry(String key, Object value) {
        if (value instanceof Map<?, ?> msgMap) {
            if (msgMap.containsKey("$ref")) {
                Message message = new Message();
                message.set$ref(convertComponentRef((String) msgMap.get("$ref")));
                return message;
            }
            return buildMessageFromMap(asStringObjectMap(msgMap), key);
        }
        Message message = new Message();
        message.setName(key);
        return message;
    }

    private Message buildMessageFromMap(Map<String, Object> msgMap, String name) {
        Message message = new Message();
        if (msgMap.containsKey("payload")) {
            message.setPayload(objectMapper.convertValue(msgMap.get("payload"), SCHEMA_TYPE));
        }
        if (msgMap.containsKey("headers")) {
            message.setHeaders(objectMapper.convertValue(msgMap.get("headers"), SCHEMA_TYPE));
        }
        if (name != null) {
            message.setName(name);
        }
        return message;
    }

    private Message tryResolveChannelMessageRef(String ref, Map<String, V3Channel> v3Channels) {
        if (ref == null || !ref.startsWith(CHANNELS_REF_PREFIX) || !ref.contains(MESSAGES_SEGMENT)) {
            return null;
        }
        String withoutPrefix = ref.substring(CHANNELS_REF_PREFIX.length());
        int msgIdx = withoutPrefix.indexOf(MESSAGES_SEGMENT);
        if (msgIdx < 0) {
            return null;
        }
        String channelKey = decodePointerToken(withoutPrefix.substring(0, msgIdx));
        String messageName = decodePointerToken(withoutPrefix.substring(msgIdx + MESSAGES_SEGMENT.length()));

        V3Channel channel = v3Channels.get(channelKey);
        if (channel == null || channel.getMessages() == null) {
            return null;
        }
        Object msgValue = channel.getMessages().get(messageName);
        if (msgValue == null) {
            return null;
        }
        if (msgValue instanceof Map<?, ?> msgMap) {
            if (msgMap.containsKey("$ref")) {
                return null;
            }
            return buildMessageFromMap(asStringObjectMap(msgMap), messageName);
        }
        return null;
    }

    private Map<String, Object> resolveMessageRef(Map<String, Object> msgMap,
                                                  Map<String, V3Channel> v3Channels) {
        if (!msgMap.containsKey("$ref")) {
            return new LinkedHashMap<>(msgMap);
        }
        String ref = (String) msgMap.get("$ref");
        Message resolved = tryResolveChannelMessageRef(ref, v3Channels);
        if (resolved != null) {
            Map<String, Object> result = new LinkedHashMap<>();
            if (resolved.getPayload() != null) {
                result.put("payload", objectMapper.convertValue(resolved.getPayload(), Map.class));
            }
            if (resolved.getHeaders() != null) {
                result.put("headers", objectMapper.convertValue(resolved.getHeaders(), Map.class));
            }
            if (resolved.getName() != null) {
                result.put("name", resolved.getName());
            }
            return result;
        }
        Map<String, Object> result = new LinkedHashMap<>(msgMap);
        result.put("$ref", convertComponentRef(ref));
        return result;
    }

    private Map<String, Object> channelMessageToMap(String key, Object value) {
        if (value instanceof Map<?, ?> msgMap) {
            Map<String, Object> result = new LinkedHashMap<>(asStringObjectMap(msgMap));
            if (result.containsKey("$ref")) {
                result.put("$ref", convertComponentRef((String) result.get("$ref")));
            }
            return result;
        }
        return Map.of("name", key);
    }

    private String convertComponentRef(String ref) {
        if (ref == null || ref.startsWith(COMPONENTS_MESSAGES_PREFIX)) {
            return ref;
        }
        if (ref.startsWith(CHANNELS_REF_PREFIX) && ref.contains(MESSAGES_SEGMENT)) {
            String messageName = ref.substring(ref.lastIndexOf(MESSAGES_SEGMENT) + MESSAGES_SEGMENT.length());
            return COMPONENTS_MESSAGES_PREFIX + messageName;
        }
        return ref;
    }

    private void normalizeReplyOperation(String operationKey, V3Operation v3Op,
                                         AsyncapiV3Specification v3,
                                         Map<String, Channel> v2Channels,
                                         Set<OperationObject> declaredOperations) {
        V3Reply reply = v3Op.getReply();
        if (reply == null || reply.getChannel() == null || reply.getChannel().getRef() == null) {
            return;
        }

        String replyChannelKey = resolveRefToKey(reply.getChannel().getRef());
        if (replyChannelKey == null) {
            return;
        }

        Map<String, V3Channel> v3Channels = v3.getChannels();
        V3Channel replyV3Channel = v3Channels != null ? v3Channels.get(replyChannelKey) : null;
        String replyAddress = replyV3Channel != null && replyV3Channel.getAddress() != null
                ? replyV3Channel.getAddress() : replyChannelKey;

        Channel replyV2Channel = v2Channels.computeIfAbsent(replyAddress, k -> {
            Channel ch = new Channel();
            if (replyV3Channel != null) {
                ch.setDescription(replyV3Channel.getDescription());
                ch.setParameters(replyV3Channel.getParameters());
                ch.setBindings(replyV3Channel.getBindings());
            }
            return ch;
        });

        OperationObject replyOp = new OperationObject();
        replyOp.setSummary(v3Op.getSummary() != null ? v3Op.getSummary() + " (reply)" : "reply");
        String baseId = v3Op.getOperationId() != null ? v3Op.getOperationId() : operationKey;
        replyOp.setOperationId(baseId + "Reply");
        replyOp.setAction(ACTION_SEND.equals(v3Op.getAction()) ? ACTION_RECEIVE : ACTION_SEND);
        if (replyV3Channel != null) {
            replyOp.setMaasClassifierName(replyV3Channel.getMaasClassifierName());
        }

        if (reply.getMessages() != null && !reply.getMessages().isEmpty()) {
            replyOp.setMessage(convertMessageList(reply.getMessages(), v3Channels));
        } else if (replyV3Channel != null && replyV3Channel.getMessages() != null) {
            replyOp.setMessage(convertChannelMessages(replyV3Channel.getMessages()));
        }

        // The generated reply never replaces an operation declared on the reply channel.
        if (ACTION_SEND.equals(v3Op.getAction())) {
            if (!declaredOperations.contains(replyV2Channel.getSubscribe())) {
                replyV2Channel.setSubscribe(replyOp);
            }
        } else if (!declaredOperations.contains(replyV2Channel.getPublish())) {
            replyV2Channel.setPublish(replyOp);
        }
    }

    private String resolveRefToKey(String ref) {
        if (ref.startsWith(CHANNELS_REF_PREFIX)) {
            return decodePointerToken(ref.substring(CHANNELS_REF_PREFIX.length()));
        }
        return ref;
    }

    private static String decodePointerToken(String token) {
        try {
            return URI.create("#" + token).getFragment().replace("~1", "/").replace("~0", "~");
        } catch (IllegalArgumentException e) {
            return token;
        }
    }

    // Safe cast: Jackson deserializes JSON objects as Map<String, Object>
    @SuppressWarnings("unchecked")
    private Map<String, Object> asStringObjectMap(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }
}
