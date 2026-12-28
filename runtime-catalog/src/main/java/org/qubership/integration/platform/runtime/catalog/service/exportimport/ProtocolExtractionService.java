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

package org.qubership.integration.platform.runtime.catalog.service.exportimport;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FilenameUtils;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.impl.AsyncapiSpecificationParser;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;



@Slf4j
@Service
public class ProtocolExtractionService {
    private static final String UNABLE_TO_DEFINE_FILE_EXTENSION = "Can't define specification file extension";
    private static final String FILE_LIST_IS_EMPTY_ERROR_MESSAGE = "File list is empty";
    private static final String XSD_EXTENSION = "xsd";
    private static final String WSDL_EXTENSION = "wsdl";
    private static final String PROTOBUF_EXTENSION = "proto";
    private static final String YAML_EXTENSION = "yaml";
    private static final String YML_EXTENSION = "yml";
    private static final String JSON_EXTENSION = "json";
    private static final String GRAPHQL_EXTENSION = "graphql";
    private static final String GRAPHQLS_EXTENSION = "graphqls";
    private static final String GQL_EXTENSION = "gql";
    private static final Set<String> SUPPORTED_API_EXTENSIONS = Set.of(
            YAML_EXTENSION, YML_EXTENSION, JSON_EXTENSION, WSDL_EXTENSION,
            PROTOBUF_EXTENSION, GRAPHQL_EXTENSION, GRAPHQLS_EXTENSION, GQL_EXTENSION);
    private static final String SWAGGER = "swagger";
    private static final String OPENAPI = "openapi";
    private static final String ASYNCAPI = "asyncapi";
    private static final String METAMODEL_DYNAMIC_METADATA = "dynamicMetadata";
    private static final String METAMODEL_LAYOUTS = "layouts";
    private static final String METAMODEL_STATIC_METADATA = "staticMetadata";
    private static final String METAMODEL_VALIDATIONS = "validations";


    private final ObjectMapper objectMapper;
    private final YAMLMapper yamlExportImportMapper;

    @Autowired
    public ProtocolExtractionService(@Qualifier("primaryObjectMapper") ObjectMapper objectMapper, YAMLMapper yamlExportImportMapper) {
        this.objectMapper = objectMapper;
        this.yamlExportImportMapper = yamlExportImportMapper;
    }

    public OperationProtocol getOperationProtocol(Collection<MultipartFile> files) {
        if (files.isEmpty()) {
            throw new SpecificationImportException(FILE_LIST_IS_EMPTY_ERROR_MESSAGE);
        }

        OperationProtocol detected = null;
        String detectedFilename = null;
        SpecificationImportException supportedFailure = null;
        SpecificationImportException otherFailure = null;
        for (MultipartFile file : files) {
            try {
                OperationProtocol protocol = detectFileProtocol(file);
                if (protocol != null) {
                    if (detected != null && detected != protocol) {
                        throw new SpecificationImportException(
                                "The upload contains " + definitionFormatWithArticle(detected)
                                        + " definition in " + detectedFilename
                                        + " and " + definitionFormatWithArticle(protocol)
                                        + " definition in " + file.getOriginalFilename()
                                        + ". Upload each definition and its dependencies separately.");
                    }
                    if (detected == null) {
                        detected = protocol;
                        detectedFilename = file.getOriginalFilename();
                    }
                }
            } catch (IOException | JacksonException e) {
                String filename = file.getOriginalFilename();
                SpecificationImportException current = new SpecificationImportException(e instanceof StreamReadException
                        ? "Cannot read the API protocol from '" + filename + "'. Correct the document syntax and retry."
                        : "Cannot read the uploaded file '" + filename + "'. Select the file again and retry.", e);
                if (isSupportedApiExtension(filename)) {
                    if (supportedFailure == null) {
                        supportedFailure = current;
                    } else {
                        supportedFailure.addSuppressed(current);
                    }
                } else {
                    if (otherFailure == null) {
                        otherFailure = current;
                    } else {
                        otherFailure.addSuppressed(current);
                    }
                }
            }
        }
        if (detected != null) {
            return detected;
        }
        if (supportedFailure != null) {
            if (otherFailure != null) {
                supportedFailure.addSuppressed(otherFailure);
            }
            throw supportedFailure;
        }
        if (otherFailure != null) {
            throw otherFailure;
        }
        return null;
    }

    private static String definitionFormatWithArticle(OperationProtocol protocol) {
        return switch (protocol) {
            case HTTP -> "an OpenAPI";
            case SOAP -> "a WSDL";
            case AMQP -> "an AMQP AsyncAPI";
            case KAFKA -> "a Kafka AsyncAPI";
            case GRAPHQL -> "a GraphQL";
            case GRPC -> "a Protobuf";
            case METAMODEL -> "a Metamodel";
        };
    }

    private static boolean isSupportedApiExtension(String filename) {
        String extension = FilenameUtils.getExtension(filename);
        return extension != null && SUPPORTED_API_EXTENSIONS.contains(extension.toLowerCase(Locale.ROOT));
    }

    OperationProtocol detectFileProtocol(MultipartFile file) throws IOException {
        String fileExtension = FilenameUtils.getExtension(file.getOriginalFilename());
        if (XSD_EXTENSION.equalsIgnoreCase(fileExtension)) {
            return null;
        }
        if (WSDL_EXTENSION.equalsIgnoreCase(fileExtension)) {
            return OperationProtocol.SOAP;
        }
        if (GRAPHQL_EXTENSION.equalsIgnoreCase(fileExtension)
                || GRAPHQLS_EXTENSION.equalsIgnoreCase(fileExtension)
                || GQL_EXTENSION.equalsIgnoreCase(fileExtension)) {
            return OperationProtocol.GRAPHQL;
        }
        if (PROTOBUF_EXTENSION.equalsIgnoreCase(fileExtension)) {
            return OperationProtocol.GRPC;
        }
        ObjectMapper mapper = YAML_EXTENSION.equalsIgnoreCase(fileExtension) || YML_EXTENSION.equalsIgnoreCase(fileExtension)
                ? yamlExportImportMapper : objectMapper;
        return getProtocolFromNode(mapper.readTree(file.getInputStream()), file.getOriginalFilename());
    }

    private OperationProtocol getProtocolFromNode(JsonNode jsonNode, String sourceName) {
        if (jsonNode != null) {
            if (jsonNode.has(SWAGGER) || jsonNode.has(OPENAPI)) {
                return OperationProtocol.HTTP;
            } else if (jsonNode.has(ASYNCAPI)) {
                return getProtocolFromAsyncSpec(jsonNode, sourceName);
            } else if (Stream.of(METAMODEL_DYNAMIC_METADATA, METAMODEL_STATIC_METADATA,
                    METAMODEL_LAYOUTS, METAMODEL_VALIDATIONS).allMatch(jsonNode::has)) {
                return OperationProtocol.METAMODEL;
            }
        }
        return null;
    }

    private OperationProtocol getProtocolFromAsyncSpec(JsonNode jsonNode, String sourceName) {
        try {
            String protocol = AsyncapiSpecificationParser.resolveProtocol(jsonNode, null, sourceName);
            return protocol == null ? null : OperationProtocol.fromValue(protocol);
        } catch (SpecificationParserException e) {
            throw new SpecificationImportException(e.getMessage(), e);
        }
    }

    public OperationProtocol getProtocol(String specificationType) {
        if (OperationProtocol.SOAP.type.equals(specificationType)) {
            return OperationProtocol.SOAP;
        } else if (OperationProtocol.HTTP.type.equals(specificationType)) {
            return OperationProtocol.HTTP;
        } else if (OperationProtocol.KAFKA.type.equals(specificationType)) {
            return OperationProtocol.KAFKA;
        } else if (OperationProtocol.GRPC.type.equals(specificationType)) {
            return OperationProtocol.GRPC;
        } else {
            return OperationProtocol.fromValue(specificationType);
        }
    }

}
