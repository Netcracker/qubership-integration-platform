package org.qubership.integration.platform.runtime.catalog.service.extractor;

import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.parsers.Parser;
import org.qubership.integration.platform.parsers.SpecificationParser;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.impl.AsyncapiSpecificationParser;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.SwaggerSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.qubership.integration.platform.runtime.catalog.adapters.SpecificationSourceAdapter.toParserSources;

final class OperationSourceParser {
    private enum ParseMode { UPLOAD, STORED }

    private final GraphqlSpecificationParser graphqlParser;
    private final Map<String, SpecificationParser> parsers = new HashMap<>();

    OperationSourceParser(List<SpecificationParser> registeredParsers) {
        for (SpecificationParser parser : registeredParsers) {
            Parser registration = parser.getClass().getAnnotation(Parser.class);
            if (registration != null) {
                parsers.put(registration.value(), parser);
            }
        }
        graphqlParser = parsers.get(OperationProtocol.GRAPHQL.getType()) instanceof GraphqlSpecificationParser parser ? parser : null;
    }

    GraphqlSpecificationParser graphqlParser() {
        return graphqlParser;
    }

    WsdlSpecificationParser wsdlParser() {
        SpecificationParser parser = parsers.get(OperationProtocol.SOAP.getType());
        if (!(parser instanceof WsdlSpecificationParser wsdl)) {
            throw new SpecificationImportException("No specification parser is registered for protocol 'soap'");
        }
        return wsdl;
    }

    ParsedSystemModel parseUpload(String parserName, String groupId, Collection<SpecificationSource> sources, Consumer<String> onWarning) {
        return parse(parserName, groupId, sources, onWarning, ParseMode.UPLOAD, null, null);
    }

    List<ParsedOperation> parseStored(OperationProtocol protocol, List<SpecificationSource> sources, Operation operation) {
        if (sources.isEmpty() || protocol == null) {
            throw new SpecificationImportException("The API must have a source file and a protocol");
        }
        for (SpecificationSource source : sources) {
            if (protocol != OperationProtocol.HTTP && protocol != OperationProtocol.SOAP && source.getSource() == null) {
                String path = StringUtils.defaultIfBlank(source.getArchiveFilePath(), source.getName());
                throw new SpecificationImportException("Missing source file '" + path + "'");
            }
        }
        return parse(protocol.getType(), null, sources, ignored -> { }, ParseMode.STORED,
                operation, protocol).getOperations();
    }

    List<ParsedOperation> parseSelected(SystemModel model, List<SwaggerSpecificationParser.OperationLocation> locations) {
        SpecificationParser parser = parsers.get(OperationProtocol.HTTP.getType());
        if (!(parser instanceof SwaggerSpecificationParser swagger)) {
            throw new SpecificationImportException(
                    "No specification parser is registered for protocol '" + OperationProtocol.HTTP.getType() + "'");
        }
        return swagger.parseOperations(toParserSources(model.getSpecificationSources()), locations, ignored -> { }).getOperations();
    }

    private ParsedSystemModel parse(
            String parserName, String groupId, Collection<SpecificationSource> sources,
            Consumer<String> onWarning, ParseMode mode, Operation operation, OperationProtocol protocol) {
        SpecificationParser parser = parsers.get(parserName);
        if (parser == null) {
            throw new SpecificationImportException("No specification parser is registered for protocol '" + parserName + "'");
        }
        List<org.qubership.integration.platform.parsers.SpecificationSource> parserSources = toParserSources(sources);
        try {
            if (parser instanceof SwaggerSpecificationParser swagger) {
                if (operation != null && operation.getPath() != null && operation.getMethod() != null) {
                    return swagger.parseOperation(parserSources, operation.getPath(), operation.getMethod(), onWarning);
                }
                return mode == ParseMode.UPLOAD ? swagger.parseUploadedSpecification(parserSources, onWarning)
                        : swagger.parseStoredSpecification(parserSources);
            }
            if (parser instanceof WsdlSpecificationParser wsdl) {
                return wsdl.parseStoredSpecification(parserSources);
            }
            if (parser instanceof AsyncapiSpecificationParser async) {
                return async.parseSpecification(parserSources, protocol == null ? null : protocol.getValue());
            }
            if (parser instanceof GraphqlSpecificationParser graphql) {
                return graphql.parseStoredSpecification(parserSources);
            }
            return parser.parseSpecification(groupId, parserSources, onWarning);
        } catch (SpecificationParserException e) {
            String message = e.getCause() instanceof SpecificationParserException detail ? detail.getMessage() : e.getMessage();
            throw new SpecificationImportException(message, e);
        }
    }
}
