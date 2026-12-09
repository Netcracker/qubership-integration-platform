package org.qubership.integration.platform.codegen.graphql;

import com.graphql_java_generator.plugin.conf.GenerateCodeCommonConfiguration;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.codegen.graphql.configuration.GraphQLCodegenConfiguration;
import org.qubership.integration.platform.codegen.model.CodegenSpecificationSource;
import org.qubership.integration.platform.codegen.model.CodegenSystemModel;
import org.qubership.integration.platform.io.model.exportimport.system.OperationProtocol;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphQLCodeGeneratorTest {

    private final GraphQLCodeGenerator generator = createGenerator();

    @Test
    void generatesDtosDeclaredInCompanionGraphqlSource() throws Exception {
        var root = source("api.graphql", "type Query { payment: Payment }", true);
        var companion = source("payments.graphql", """
                type Payment { id: ID! }
                extend type Query { refunds: [Payment!]! }
                """, false);

        Map<String, String> generated = generator.generateCode(model(List.of(companion, root)));

        assertTrue(generated.keySet().stream().anyMatch(name -> name.endsWith(".Payment")),
                () -> "Expected Payment DTO in " + generated.keySet());
    }

    @Test
    void generatesDtosReferencedOnlyByCompanionQueryExtension() throws Exception {
        var root = source("api.graphql", "type Query { ping: String }", true);
        var companion = source("payments.graphql", """
                type Payment { id: ID! }
                extend type Query { refunds: [Payment!]! }
                """, false);

        Map<String, String> generated = generator.generateCode(model(List.of(root, companion)));

        assertTrue(generated.keySet().stream().anyMatch(name -> name.endsWith(".Payment")),
                () -> "Expected Payment DTO in " + generated.keySet());
    }

    @Test
    void generatesDtosFromSingleGraphqlSource() throws Exception {
        var single = source("api.graphql", """
                type Query { payment: Payment }
                type Payment { id: ID! }
                """, true);

        Map<String, String> generated = generator.generateCode(model(List.of(single)));

        assertTrue(generated.keySet().stream().anyMatch(name -> name.endsWith(".Payment")),
                () -> "Expected Payment DTO in " + generated.keySet());
    }

    private static GraphQLCodeGenerator createGenerator() {
        GraphQLCodegenConfiguration config = new GraphQLCodegenConfiguration();
        var parserFactory = config.graphqlCodeDocumentParserFactory(
                GraphQLCodegenConfiguration.graphqlParser(),
                GraphQLCodegenConfiguration.graphqlSdlParserOptions());
        Function<String, GenerateCodeCommonConfiguration> baseFactory = config.codeConfigurationFactory();
        Function<String, GenerateCodeCommonConfiguration> defaultTemplateFactory = packageName -> {
            GenerateCodeCommonConfiguration delegate = baseFactory.apply(packageName);
            return (GenerateCodeCommonConfiguration) Proxy.newProxyInstance(
                    GenerateCodeCommonConfiguration.class.getClassLoader(),
                    new Class<?>[]{GenerateCodeCommonConfiguration.class},
                    (proxy, method, args) -> "getTemplates".equals(method.getName())
                            ? Map.of() : method.invoke(delegate, args));
        };
        var pojoFactory = config.graphqlPojoGeneratorFactory(defaultTemplateFactory, parserFactory);
        return new GraphQLCodeGenerator(pojoFactory);
    }

    private static CodegenSystemModel model(List<CodegenSpecificationSource> sources) {
        return new CodegenSystemModel() {
            @Override
            public String getId() {
                return "payments-v1";
            }

            @Override
            public String getName() {
                return "1.0.0";
            }

            @Override
            public String getSystemName() {
                return "Billing";
            }

            @Override
            public String getGroupName() {
                return "Payments";
            }

            @Override
            public OperationProtocol getProtocol() {
                return OperationProtocol.GRAPHQL;
            }

            @Override
            public List<CodegenSpecificationSource> getSpecificationSources() {
                return sources;
            }
        };
    }

    private static CodegenSpecificationSource source(String name, String text, boolean main) {
        return new CodegenSpecificationSource() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public String getSource() {
                return text;
            }

            @Override
            public boolean isMainSource() {
                return main;
            }
        };
    }
}
