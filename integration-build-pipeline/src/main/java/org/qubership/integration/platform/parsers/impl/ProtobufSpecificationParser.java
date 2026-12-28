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

import com.squareup.wire.schema.Field;
import com.squareup.wire.schema.Location;
import com.squareup.wire.schema.internal.parser.*;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.parsers.Parser;
import org.qubership.integration.platform.parsers.SpecificationParser;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedOperationImpl;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.parsers.model.ParsedSystemModelImpl;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;


@Slf4j
@Parser("protobuf")
public class ProtobufSpecificationParser implements SpecificationParser {
    private static final String JAVA_PACKAGE_OPTION_NAME = "java_package";
    private static final Pattern MAP_TYPE_REGEX =
            Pattern.compile("^map<\\s*([a-zA-Z0-9_\\-.]+)\\s*,\\s*([a-zA-Z0-9_\\-.]+)\\s*>$");

    private static final String SCHEMA_ID_NODE_NAME = "$id";
    private static final String SCHEMA_HEADER_NODE_NAME = "$schema";
    private static final String DEFINITIONS_NODE_NAME = "definitions";
    private static final Set<String> WELL_KNOWN_TYPE_FILES = Set.of(
            "google/protobuf/any.proto",
            "google/protobuf/api.proto",
            "google/protobuf/compiler/plugin.proto",
            "google/protobuf/descriptor.proto",
            "google/protobuf/duration.proto",
            "google/protobuf/empty.proto",
            "google/protobuf/field_mask.proto",
            "google/protobuf/source_context.proto",
            "google/protobuf/struct.proto",
            "google/protobuf/timestamp.proto",
            "google/protobuf/type.proto",
            "google/protobuf/wrappers.proto");

    private final ObjectMapper objectMapper;

    public ProtobufSpecificationParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public ParsedSystemModel parseSpecification(
            String groupId,
            Collection<SpecificationSource> sources,
            Consumer<String> messageHandler
    ) {
        try {
            List<ProtoFileElement> protoFiles = parseProtoFiles(sources);
            ObjectNode typeDefinitions = buildTypeDefinitions(protoFiles, readWellKnownTypes(protoFiles));
            List<ParsedOperation> operations = getOperations(protoFiles, typeDefinitions);

            return ParsedSystemModelImpl.builder()
                    .rootSourceName(rootSourceName(protoFiles, sources))
                    .operations(operations)
                    .build();
        } catch (Exception e) {
            throw new SpecificationParserException(SPECIFICATION_FILE_PROCESSING_ERROR, e);
        }
    }

    public record SourceMetadata(String root, ServicePackages packages) {
        public static final SourceMetadata EMPTY = new SourceMetadata(null, ServicePackages.EMPTY);
    }

    public static SourceMetadata readSourceMetadata(Collection<SpecificationSource> sources) {
        List<SpecificationSource> available = sources.stream().filter(source -> source.getSource() != null).toList();
        List<ProtoFileElement> files = parseProtoFiles(available);
        String root = sources.stream().filter(SpecificationSource::isMainSource).map(SpecificationSource::getName)
                .findFirst().orElseGet(() -> rootSourceName(files, available));
        return new SourceMetadata(root, new ServicePackages(files));
    }

    public static ServicePackages readServicePackages(Collection<SpecificationSource> sources) {
        return readSourceMetadata(sources).packages();
    }

    public static final class ServicePackages {
        public static final ServicePackages EMPTY = new ServicePackages(List.of());

        private final Map<String, String> javaPackagesByProtoService = new HashMap<>();
        private final Map<String, String> protoPackagesByJavaService = new HashMap<>();

        private ServicePackages(List<ProtoFileElement> files) {
            for (ProtoFileElement file : files) {
                String protoPackage = StringUtils.defaultString(file.getPackageName());
                String javaPackage = StringUtils.defaultString(getJavaPackageName(file));
                for (ServiceElement service : file.getServices()) {
                    javaPackagesByProtoService.put(buildFullyQualifiedName(protoPackage, service.getName()), javaPackage);
                    protoPackagesByJavaService.put(buildFullyQualifiedName(javaPackage, service.getName()), protoPackage);
                }
            }
        }

        public String javaServiceName(String protoPackage, String service, String javaPackageHint) {
            String javaPackage = javaPackagesByProtoService.getOrDefault(
                    buildFullyQualifiedName(protoPackage, service), javaPackageHint);
            return buildFullyQualifiedName(javaPackage, service);
        }

        public String protobufPackage(String javaServiceName) {
            return protoPackagesByJavaService.get(javaServiceName);
        }
    }

    private static List<ProtoFileElement> parseProtoFiles(Collection<SpecificationSource> sources) {
        return sources.stream().filter(ProtobufSpecificationParser::isProtobufFile)
                .map(ProtobufSpecificationParser::parseProtobuf)
                .collect(Collectors.toList());
    }

    private static List<ProtoFileElement> readWellKnownTypes(List<ProtoFileElement> files) throws IOException {
        Set<String> provided = files.stream().map(file -> file.getLocation().getPath()).collect(Collectors.toSet());
        List<ProtoFileElement> pending = new ArrayList<>(files);
        List<ProtoFileElement> wellKnownFiles = new ArrayList<>();
        for (int index = 0; index < pending.size(); index++) {
            ProtoFileElement file = pending.get(index);
            List<String> imports = Stream.concat(file.getImports().stream(), file.getPublicImports().stream())
                    .filter(WELL_KNOWN_TYPE_FILES::contains).filter(provided::add).toList();
            for (String name : imports) {
                try (InputStream source = ProtobufSpecificationParser.class.getResourceAsStream("/" + name)) {
                    if (source != null) {
                        ProtoFileElement imported = parseProtobuf(new SpecificationSource(
                                name, new String(source.readAllBytes(), StandardCharsets.UTF_8)));
                        wellKnownFiles.add(imported);
                        pending.add(imported);
                    }
                }
            }
        }
        return wellKnownFiles;
    }

    public static String selectRootSourceName(Collection<SpecificationSource> sources) {
        return rootSourceName(parseProtoFiles(sources), sources);
    }

    private static String rootSourceName(List<ProtoFileElement> protoFiles, Collection<SpecificationSource> sources) {
        Set<String> markedRoots = sources.stream()
                .filter(SpecificationSource::isMainSource)
                .map(SpecificationSource::getName)
                .collect(Collectors.toSet());
        List<ProtoFileElement> rpcFiles = protoFiles.stream()
                .filter(file -> file.getServices().stream().anyMatch(service -> !service.getRpcs().isEmpty()))
                .toList();
        Set<ProtoFileElement> imported = importedSources(protoFiles, rpcFiles);
        List<ProtoFileElement> roots = rpcFiles.isEmpty() ? protoFiles : rpcFiles;
        return roots.stream()
                .min(Comparator
                        .comparing((ProtoFileElement file) -> !markedRoots.contains(file.getLocation().getPath()))
                        .thenComparing(imported::contains)
                        .thenComparing(file -> file.getLocation().getPath()))
                .map(file -> file.getLocation().getPath())
                .orElse(null);
    }

    private static Set<ProtoFileElement> importedSources(List<ProtoFileElement> files, List<ProtoFileElement> rpcFiles) {
        Map<Path, ProtoFileElement> byPath = new HashMap<>();
        files.forEach(file -> byPath.put(Path.of(file.getLocation().getPath()).normalize(), file));
        Set<ProtoFileElement> imported = new HashSet<>();
        Deque<ProtoFileElement> pending = new ArrayDeque<>(rpcFiles);
        while (!pending.isEmpty()) {
            ProtoFileElement file = pending.remove();
            Path importer = Path.of(file.getLocation().getPath());
            Stream.concat(file.getImports().stream(), file.getPublicImports().stream()).map(Path::of)
                    .map(path -> byPath.getOrDefault(importer.resolveSibling(path).normalize(), byPath.get(path.normalize())))
                    .filter(Objects::nonNull)
                    .filter(imported::add)
                    .forEach(pending::add);
        }
        return imported;
    }

    private ObjectNode buildTypeDefinitions(List<ProtoFileElement> protoFiles, List<ProtoFileElement> wellKnownFiles) {
        ObjectNode definitions = objectMapper.createObjectNode();
        createBuiltinTypes().forEach(definitions::set);
        Set<String> typeNames = Stream.concat(wellKnownFiles.stream(), protoFiles.stream())
                .flatMap(file -> file.getTypes().stream().flatMap(type -> typeNames(type, file.getPackageName())))
                .collect(Collectors.toSet());
        wellKnownFiles.stream()
                .flatMap(file -> buildFileDefinitions(file, typeNames))
                .forEach(entry -> {
                    ObjectNode definition = (ObjectNode) entry.getValue();
                    definition.remove("description");
                    definitions.set(entry.getKey(), protoJsonType(entry.getKey(), definition));
                });
        protoFiles.stream()
                .flatMap(file -> buildFileDefinitions(file, typeNames))
                .forEach(entry -> definitions.set(
                        entry.getKey(), protoJsonType(entry.getKey(), (ObjectNode) entry.getValue())));
        return definitions;
    }

    private ObjectNode protoJsonType(String name, ObjectNode descriptorSchema) {
        ObjectNode schema = objectMapper.createObjectNode();
        return switch (name) {
            case "google.protobuf.FieldMask" -> schema.put("type", "string");
            case "google.protobuf.Timestamp" -> schema.put("type", "string").put("format", "date-time");
            case "google.protobuf.Duration" -> schema.put("type", "string").put("pattern", "^-?[0-9]+(?:\\.[0-9]{1,9})?s$");
            case "google.protobuf.Value" -> schema;
            case "google.protobuf.Struct" -> schema.put("type", "object");
            case "google.protobuf.ListValue" -> schema.put("type", "array");
            case "google.protobuf.NullValue" -> schema.put("type", "null");
            case "google.protobuf.Any" -> {
                schema.put("type", "object").putArray("required").add("@type");
                schema.putObject("properties").putObject("@type").put("type", "string");
                yield schema;
            }
            case "google.protobuf.StringValue", "google.protobuf.BytesValue" -> wrapper(schema, "string");
            case "google.protobuf.BoolValue" -> wrapper(schema, "boolean");
            case "google.protobuf.Int32Value", "google.protobuf.UInt32Value" -> wrapper(schema, "integer", "string");
            case "google.protobuf.Int64Value", "google.protobuf.UInt64Value" -> wrapper(schema, "string", "integer");
            case "google.protobuf.DoubleValue", "google.protobuf.FloatValue" -> wrapper(schema, "number", "string");
            default -> descriptorSchema;
        };
    }

    private static ObjectNode wrapper(ObjectNode schema, String... valueTypes) {
        ArrayNode types = schema.putArray("type");
        Arrays.stream(valueTypes).forEach(types::add);
        types.add("null");
        return schema;
    }

    private static Stream<String> typeNames(TypeElement type, String scope) {
        String name = buildFullyQualifiedName(scope, type.getName());
        return Stream.concat(Stream.of(name), type.getNestedTypes().stream().flatMap(nested -> typeNames(nested, name)));
    }

    private Stream<Map.Entry<String, JsonNode>> buildFileDefinitions(ProtoFileElement file, Set<String> typeNames) {
        String fileName = Path.of(file.getLocation().getPath()).getFileName().toString();
        boolean standardType = "google.protobuf".equals(file.getPackageName())
                && WELL_KNOWN_TYPE_FILES.stream().anyMatch(path -> path.endsWith("/" + fileName));
        Function<FieldElement, String> fieldNames = field -> jsonFieldName(field, standardType);
        return file.getTypes().stream().flatMap(type ->
                buildTypeDefinitionsRecursively(type, file.getPackageName(), typeNames::contains, fieldNames));
    }

    private static String resolveTypeName(String name, String scope, Predicate<String> typeExists) {
        if (name.startsWith(".")) {
            return name.substring(1);
        }
        // Protobuf searches the innermost scope first and then its parents.
        String namespace = StringUtils.defaultString(scope);
        while (!namespace.isEmpty()) {
            String candidate = buildFullyQualifiedName(namespace, name);
            if (typeExists.test(candidate)) {
                return candidate;
            }
            int separator = namespace.lastIndexOf('.');
            namespace = separator < 0 ? "" : namespace.substring(0, separator);
        }
        return name;
    }

    private Stream<Map.Entry<String, JsonNode>> buildTypeDefinitionsRecursively(
            TypeElement type,
            String scope,
            Predicate<String> typeExists,
            Function<FieldElement, String> fieldNames
    ) {
        String name = buildFullyQualifiedName(scope, type.getName());
        Function<String, String> resolveType = reference -> resolveTypeName(reference, name, typeExists);
        return Stream.concat(
                Stream.of(Map.entry(name, buildTypeDefinition(type, resolveType, fieldNames))),
                type.getNestedTypes().stream().flatMap(nested -> buildTypeDefinitionsRecursively(nested, name, typeExists, fieldNames))
        );
    }

    private Map<String, JsonNode> createBuiltinTypes() {
        Map<String, JsonNode> m = new HashMap<>();
        m.put("float", createFloat64Schema());
        m.put("double", createFloat64Schema());
        m.put("int32", createInt32Schema());
        m.put("int64", createInt64Schema());
        m.put("uint32", createInt32Schema());
        m.put("uint64", createInt64Schema());
        m.put("sint32", createInt32Schema());
        m.put("sint64", createInt64Schema());
        m.put("fixed32", createInt32Schema());
        m.put("fixed64", createInt64Schema());
        m.put("sfixed32", createInt32Schema());
        m.put("sfixed64", createInt64Schema());
        m.put("bytes", createBytesSchema());
        return m;
    }

    private JsonNode buildTypeDefinition(TypeElement typeElement, Function<String, String> typeResolver,
                                         Function<FieldElement, String> fieldNames) {
        if (typeElement instanceof MessageElement messageElement) {
            return buildMessageDefinition(messageElement, typeResolver, fieldNames);
        } else if (typeElement instanceof EnumElement enumElement) {
            return buildEnumDefinition(enumElement);
        } else {
            return null;
        }
    }

    private JsonNode buildEnumDefinition(EnumElement enumElement) {
        ObjectNode definition = objectMapper.createObjectNode();
        addGeneralProperties(definition, enumElement);
        definition.put("type", "string");
        ArrayNode values = objectMapper.createArrayNode();
        enumElement.getConstants().stream().map(EnumConstantElement::getName).forEach(values::add);
        definition.set("enum", values);
        return definition;
    }

    private JsonNode buildMessageDefinition(MessageElement messageElement, Function<String, String> typeResolver,
                                            Function<FieldElement, String> fieldNames) {
        ObjectNode definition = objectMapper.createObjectNode();
        addGeneralProperties(definition, messageElement);

        definition.put("type", "object");

        ObjectNode properties = objectMapper.createObjectNode();
        Stream.concat(
                messageElement.getFields().stream(),
                messageElement.getOneOfs().stream().map(OneOfElement::getFields).flatMap(Collection::stream)
        ).forEach(field -> properties.set(fieldNames.apply(field), buildFieldType(field, typeResolver)));
        definition.set("properties", properties);

        List<String> requiredFieldNames = messageElement.getFields().stream()
                .filter(field -> Field.Label.REQUIRED.equals(field.getLabel()))
                .map(fieldNames)
                .toList();
        if (!requiredFieldNames.isEmpty()) {
            ArrayNode required = objectMapper.createArrayNode();
            requiredFieldNames.forEach(required::add);
            definition.set("required", required);
        }
        definition.put("additionalProperties", false);

        return definition;
    }

    private static String jsonFieldName(FieldElement field, boolean standardType) {
        String explicitName = field.getJsonName();
        if (explicitName != null) {
            return explicitName;
        }
        String name = field.getName();
        if (!standardType) {
            return name;
        }

        StringBuilder jsonName = new StringBuilder(name.length());
        boolean capitalize = false;
        for (int i = 0; i < name.length(); i++) {
            char character = name.charAt(i);
            if (character == '_') {
                capitalize = true;
            } else {
                jsonName.append(capitalize ? Character.toUpperCase(character) : character);
                capitalize = false;
            }
        }
        return jsonName.toString();
    }

    private JsonNode buildFieldType(FieldElement fieldElement, Function<String, String> typeResolver) {
        ObjectNode type;

        Matcher m = MAP_TYPE_REGEX.matcher(fieldElement.getType());
        if (m.matches()) {
            type = objectMapper.createObjectNode();
            type.put("type", "object");
            type.set("additionalProperties", buildTypeNode(m.group(2), typeResolver));
        } else {
            type = buildTypeNode(fieldElement.getType(), typeResolver);
            if (Field.Label.REPEATED.equals(fieldElement.getLabel())) {
                ObjectNode node = objectMapper.createObjectNode();
                node.put("type", "array");
                node.set("items", type);
                type = node;
            }
        }
        return type;
    }

    private ObjectNode buildTypeNode(String typeName, Function<String, String> typeResolver) {
        return switch (typeName) {
            case "double", "float",
                    "int32", "int64",
                    "uint32", "uint64",
                    "sint32", "sint64",
                    "fixed32", "fixed64",
                    "sfixed32", "sfixed64",
                    "bytes" -> buildReferenceType(typeName);
            case "bool" -> buildSimpleType("boolean");
            case "string" -> buildSimpleType("string");
            default -> buildReferenceType(typeResolver.apply(typeName));
        };
    }

    private ObjectNode buildReferenceType(String typeName) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("$ref", "#/definitions/" + typeName);
        return node;
    }

    private ObjectNode buildSimpleType(String name) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", name);
        return node;
    }

    private static String buildFullyQualifiedName(String packageName, String name) {
        return StringUtils.isEmpty(packageName) ? name : packageName + "." + name;
    }

    private void addGeneralProperties(ObjectNode typeDefinition, TypeElement typeElement) {
        String doc = typeElement.getDocumentation();
        if (!StringUtils.isBlank(doc)) {
            typeDefinition.put("description", doc);
        }
    }

    private List<ParsedOperation> getOperations(Collection<ProtoFileElement> protoFiles, ObjectNode typeDefinitions) {
        return protoFiles.stream().flatMap(protoFile -> extractOperations(protoFile, typeDefinitions))
                .collect(Collectors.toList());
    }

    private static boolean isProtobufFile(SpecificationSource source) {
        return source.getName().toLowerCase(Locale.ROOT).endsWith(".proto");
    }

    private static ProtoFileElement parseProtobuf(SpecificationSource source) {
        Location location = Location.get(source.getName());
        char[] content = source.getSource().toCharArray();
        ProtoParser parser = new ProtoParser(location, content);
        return parser.readProtoFile();
    }

    private JsonNode createFloat64Schema() {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "number");
        return node;
    }

    private JsonNode createInt32Schema() {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "number");
        node.put("format", "int32");
        return node;
    }

    private JsonNode createInt64Schema() {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "number");
        node.put("format", "int64");
        return node;
    }

    private JsonNode createBytesSchema() {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "string");
        node.put("format", "bytes");
        return node;
    }

    private Stream<ParsedOperation> extractOperations(ProtoFileElement protoFile, ObjectNode typeDefinitions) {
        String packageName = protoFile.getPackageName();
        return protoFile.getServices().stream().flatMap(service ->
            service.getRpcs().stream().map(rpc -> {
                String javaPackageName = getJavaPackageName(protoFile);
                String operationName = service.getName() + "." + rpc.getName();
                ParsedOperation operation = new ParsedOperationImpl();
                operation.setName(operationName);
                operation.setMethod(rpc.getName());
                operation.setPath(buildFullyQualifiedName(javaPackageName, service.getName()));

                String requestType = resolveTypeName(rpc.getRequestType(), packageName, typeDefinitions::has);
                String responseType = resolveTypeName(rpc.getResponseType(), packageName, typeDefinitions::has);
                JsonNode requestSchema = buildSchema(packageName, operationName, requestType, "requests", typeDefinitions);
                JsonNode responseSchema = buildSchema(packageName, operationName, responseType, "responses", typeDefinitions);

                operation.setRequestSchema(Map.of("application/json", requestSchema));

                ObjectNode responseSpecification = objectMapper.createObjectNode();
                responseSpecification.set("application/json", responseSchema);

                operation.setResponseSchemas(Map.of("200", responseSpecification));
                operation.setSpecification(buildOperationSpecification(rpc, operationName, requestSchema, responseSchema));
                return operation;
            })
        );
    }

    private static String getJavaPackageName(ProtoFileElement protofile) {
        return protofile.getOptions().stream()
            .filter(option -> JAVA_PACKAGE_OPTION_NAME.equals(option.getName()))
            .findFirst()
            .map(OptionElement::getValue)
            .map(String::valueOf)
            .orElse(protofile.getPackageName());
    }

    private JsonNode buildSchema(
            String packageName,
            String operationName,
            String typeName,
            String kind,
            ObjectNode typeDefinitions
    ) {
        ObjectNode node = buildReferenceType(typeName);
        node.put(SCHEMA_ID_NODE_NAME, String.format("http://system.catalog/schemas/%s/%s",
                kind, buildFullyQualifiedName(packageName, operationName)));
        node.put(SCHEMA_HEADER_NODE_NAME, "http://json-schema.org/draft-07/schema#");
        node.set(DEFINITIONS_NODE_NAME, filterRelatedTypes(typeDefinitions, typeName));
        return node;
    }

    ObjectNode filterRelatedTypes(ObjectNode typeDefinitions, String name) {
        ObjectNode result = objectMapper.createObjectNode();
        collectRelatedTypes(result, typeDefinitions, name);
        return result;
    }

    private void collectRelatedTypes(ObjectNode result, ObjectNode typeDefinitions, String name) {
        if (result.has(name)) {
            return;
        }
        JsonNode definition = typeDefinitions.get(name);
        if (nonNull(definition) && definition.isObject()) {
            result.set(name, definition);
            getReferencedTypeNames(definition).forEach(referencedTypeName ->
                    collectRelatedTypes(result, typeDefinitions, referencedTypeName));
        }
    }

    private Collection<String> getReferencedTypeNames(JsonNode node) {
        if (isNull(node)) {
            return Collections.emptyList();
        }

        if (node.has("$ref")) {
            String reference = node.get("$ref").asText();
            String referencedType = reference.substring(reference.lastIndexOf("/") + 1);
            return Collections.singletonList(referencedType);
        }

        JsonNode typeNode = node.get("type");
        if (isNull(typeNode)) {
            return Collections.emptyList();
        }

        if (typeNode.isObject()) {
            return getReferencedTypeNames(typeNode);
        }

        if (typeNode.asText().equals("object")) {
            List<String> types = new ArrayList<>();
            node.path("properties").values().iterator().forEachRemaining(property -> types.addAll(getReferencedTypeNames(property)));
            types.addAll(getReferencedTypeNames(node.get("additionalProperties")));
            return types;
        }
        if (typeNode.asText().equals("array")) {
            return getReferencedTypeNames(node.get("items"));
        }

        return Collections.emptyList();
    }

    private JsonNode buildOperationSpecification(RpcElement rpc, String operationName, JsonNode requestSchema, JsonNode responseSchema) {
        ObjectNode specification = objectMapper.createObjectNode();

        String doc = rpc.getDocumentation();
        if (!StringUtils.isBlank(doc)) {
            specification.put("summary", doc);
        }
        specification.put("operationId", operationName);

        specification
                .withObjectProperty("responses")
                .withObjectProperty("200")
                .withObjectProperty("content")
                .withObjectProperty("application/json")
                .set("schema", responseSchema);

        specification
                .withObjectProperty("requestBody")
                .withObjectProperty("content")
                .withObjectProperty("application/json")
                .set("schema", requestSchema);

        return specification;
    }
}
