package org.qubership.integration.platform.parsers.impl;

import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import io.swagger.v3.parser.reference.DereferencerContext;
import io.swagger.v3.parser.reference.OpenAPI31Traverser;
import io.swagger.v3.parser.reference.OpenAPIDereferencer31;
import io.swagger.v3.parser.reference.Reference;
import io.swagger.v3.parser.reference.ReferenceUtils;
import io.swagger.v3.parser.reference.ReferenceVisitor;
import io.swagger.v3.parser.reference.Traverser;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class OpenApi31SourceDereferencer extends OpenAPIDereferencer31 {

    private final Map<URI, JsonNode> sources;
    private final Set<String> missingSources = new HashSet<>();

    private OpenApi31SourceDereferencer(Map<URI, JsonNode> sources) {
        this.sources = new HashMap<>(sources);
        sources.forEach((location, document) -> {
            try {
                this.sources.putIfAbsent(URI.create(ReferenceUtils.toBaseURI(location.toASCIIString())).normalize(), document);
            } catch (Exception e) {
                throw new IllegalArgumentException(e);
            }
        });
    }

    static void resolve(SwaggerParseResult parsed, URI location, ParseOptions options, Map<URI, JsonNode> sources) {
        OpenApi31SourceDereferencer resolver = new OpenApi31SourceDereferencer(sources);
        DereferencerContext context = new DereferencerContext(parsed, null, location.toASCIIString(), options, null, null, true);
        resolver.dereference(context, Collections.emptyIterator());
        if (!resolver.missingSources.isEmpty()) {
            throw new SpecificationParserException("An OpenAPI reference does not resolve to an uploaded source or embedded schema resource");
        }
    }

    @Override
    public ReferenceVisitor buildReferenceVisitorWithContext(DereferencerContext context, Reference root, Traverser traverser) {
        root.setReferenceSet(new SourceReferences(root));
        return super.buildReferenceVisitorWithContext(context, root, traverser);
    }

    // Swagger checks membership before loading a URI. Resolve that lookup from the supplied documents only.
    private final class SourceReferences extends HashMap<String, Reference> {
        private final Reference root;

        SourceReferences(Reference root) {
            this.root = root;
        }

        @Override
        public boolean containsKey(Object key) {
            if (!super.containsKey(key)) {
                String location = (String) key;
                JsonNode source = sources.get(URI.create(location).normalize());
                if (source == null) {
                    missingSources.add(location);
                    throw new SpecificationParserException("OpenAPI source is outside the uploaded documents");
                }
                Object document = JsonMapper.shared().convertValue(source, Object.class);
                put(location, new Reference().uri(location).jsonNode(Json31.mapper().valueToTree(document))
                        .referenceSet(this).messages(root.getMessages()));
            }
            return true;
        }
    }

    @Override
    public OpenAPI31Traverser buildTraverser(DereferencerContext context) {
        return new SourceScopedTraverser(context);
    }

    private static final class SourceScopedTraverser extends OpenAPI31Traverser {
        // Swagger compares schemas structurally. A relative reference also needs its resolution base.
        private final Map<URI, Traversal> traversals = new HashMap<>();
        private final Set<URI> activeDefinitions = new HashSet<>();

        SourceScopedTraverser(DereferencerContext context) {
            super(context);
        }

        @Override
        public Schema<?> traverseSchema(Schema schema, ReferenceVisitor visitor, List<String> enclosingIds) {
            URI base = schemaBase(visitor, enclosingIds);
            Traversal traversal = traversals.computeIfAbsent(base, ignored -> new Traversal(new HashSet<>(), new HashMap<>()));
            Set<Object> previousVisiting = visiting;
            HashMap<Object, Object> previousVisited = visitedMap;
            visiting = traversal.visiting();
            visitedMap = traversal.visited();
            try {
                resolveDefinitions(schema, visitor, enclosingIds);
                return super.traverseSchema(schema, visitor, enclosingIds);
            } finally {
                visiting = previousVisiting;
                visitedMap = previousVisited;
            }
        }

        private void resolveDefinitions(Schema<?> schema, ReferenceVisitor visitor, List<String> enclosingIds) {
            if (schema == null || schema.getExtensions() == null
                    || !(schema.getExtensions().get("$defs") instanceof Map<?, ?> definitions)) {
                return;
            }
            List<String> ids = new ArrayList<>(enclosingIds);
            if (schema.get$id() != null) {
                ids.add(schema.get$id());
            }
            URI base = schemaBase(visitor, ids);
            if (!activeDefinitions.add(base)) {
                return;
            }
            try {
                Map<String, Object> resolved = new LinkedHashMap<>();
                definitions.forEach((name, value) -> {
                    Object definition = value;
                    if (value instanceof Map<?, ?>) {
                        Schema<?> parsed = Json31.mapper().convertValue(value, Schema.class);
                        definition = traverseSchema(parsed, visitor, new ArrayList<>(ids));
                    }
                    resolved.put(name.toString(), definition);
                });
                schema.getExtensions().put("$defs", resolved);
            } finally {
                activeDefinitions.remove(base);
            }
        }

        private static URI schemaBase(ReferenceVisitor visitor, List<String> enclosingIds) {
            try {
                URI base = URI.create(visitor.toBaseURI(""));
                for (String id : enclosingIds) {
                    base = base.resolve(ReferenceUtils.toBaseURI(id));
                }
                return base.normalize();
            } catch (Exception e) {
                throw new IllegalArgumentException(e);
            }
        }
    }

    private record Traversal(Set<Object> visiting, HashMap<Object, Object> visited) {
    }
}
