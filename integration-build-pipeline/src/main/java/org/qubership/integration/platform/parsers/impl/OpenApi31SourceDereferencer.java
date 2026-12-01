package org.qubership.integration.platform.parsers.impl;

import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import io.swagger.v3.parser.reference.DereferencerContext;
import io.swagger.v3.parser.reference.OpenAPI31Traverser;
import io.swagger.v3.parser.reference.OpenAPIDereferencer31;
import io.swagger.v3.parser.reference.ReferenceUtils;
import io.swagger.v3.parser.reference.ReferenceVisitor;

import java.net.URI;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class OpenApi31SourceDereferencer extends OpenAPIDereferencer31 {

    static void resolve(SwaggerParseResult parsed, String location, ParseOptions options) {
        DereferencerContext context = new DereferencerContext(parsed, null, location, options, null, null, true);
        new OpenApi31SourceDereferencer().dereference(context, Collections.emptyIterator());
    }

    @Override
    public OpenAPI31Traverser buildTraverser(DereferencerContext context) {
        return new SourceScopedTraverser(context);
    }

    private static final class SourceScopedTraverser extends OpenAPI31Traverser {
        // Swagger compares schemas structurally. A relative reference also needs its resolution base.
        private final Map<URI, Traversal> traversals = new HashMap<>();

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
                return super.traverseSchema(schema, visitor, enclosingIds);
            } finally {
                visiting = previousVisiting;
                visitedMap = previousVisited;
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
