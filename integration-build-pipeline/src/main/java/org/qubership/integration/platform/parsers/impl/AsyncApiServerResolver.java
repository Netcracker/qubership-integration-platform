package org.qubership.integration.platform.parsers.impl;

import org.qubership.integration.platform.parsers.SpecificationParserException;
import tools.jackson.core.JsonPointer;
import tools.jackson.databind.JsonNode;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

final class AsyncApiServerResolver {
    private AsyncApiServerResolver() {
    }

    static String firstProtocol(ReferenceResolver references) {
        return declaredServers(references).values().stream()
                .map(SelectedServer::protocol).filter(value -> value != null)
                .map(AsyncApiServerResolver::canonicalProtocol).findFirst()
                .orElseGet(() -> resolveFallbackXProtocol(references.document()));
    }

    private static String resolveFallbackXProtocol(JsonNode document) {
        if (document == null) {
            return null;
        }
        String xProtocol = document.path("info").path("x-protocol").stringValue(null);
        return xProtocol != null && !xProtocol.isBlank() ? canonicalProtocol(xProtocol) : null;
    }

    record ResolvedServers(String protocol, List<SelectedServer> servers) { }

    record SelectedServer(String name, String protocol, String address) { }

    static ResolvedServers resolveServers(ReferenceResolver references, String serviceProtocol) {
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
                .findFirst().map(AsyncApiServerResolver::canonicalProtocol).orElse(null);
        return firstProtocol == null ? new ResolvedServers(hint, List.copyOf(declared.values()))
                : new ResolvedServers(firstProtocol, filterServersByProtocol(declared.values(), firstProtocol));
    }

    private static List<SelectedServer> filterServersByProtocol(Collection<SelectedServer> servers, String protocol) {
        return protocol == null ? List.of()
                : servers.stream().filter(server -> protocol.equals(canonicalProtocol(server.protocol()))).toList();
    }

    private static Map<String, SelectedServer> declaredServers(ReferenceResolver references) {
        Map<String, SelectedServer> servers = new LinkedHashMap<>();
        if (references.document() != null) {
            for (Map.Entry<String, JsonNode> entry : references.document().path("servers").properties()) {
                String name = entry.getKey();
                JsonNode server = references.resolve(entry.getValue(), "servers." + name).value();
                servers.put(name, selectedServer(name, server, references.isV3()));
            }
        }
        return servers;
    }

    private static SelectedServer selectedServer(String name, JsonNode server, boolean v3) {
        String address = v3 ? server.path("host").asText("") + server.path("pathname").asText("") : server.path("url").stringValue(null);
        String protocol = server.path("protocol").stringValue(null);
        return new SelectedServer(name, protocol == null || protocol.isBlank() ? null : protocol, address);
    }

    private static boolean collectOperationServerRestrictions(
            ReferenceResolver references, Map<String, SelectedServer> declared, Map<String, SelectedServer> restricted) {
        boolean unrestricted = false;
        if (references.isV3()) {
            for (Map.Entry<String, JsonNode> entry : references.document().path("operations").properties()) {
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
            for (Map.Entry<String, JsonNode> entry : references.document().path("channels").properties()) {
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
                String ref = entry.path("$ref").stringValue(null);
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

    record ResolvedNode(JsonNode value, String path) { }

    record ReferenceResolver(JsonNode document, String sourceName) {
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
                String ref = current.path("$ref").stringValue(null);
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

    static String canonicalProtocol(String protocol) {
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
}
