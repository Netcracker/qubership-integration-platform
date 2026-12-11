package org.qubership.integration.platform.codegen.graphql;

import com.graphql_java_generator.plugin.conf.GenerateCodeCommonConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.qubership.integration.platform.codegen.graphql.configuration.GraphQLCodegenConfiguration;
import org.qubership.integration.platform.codegen.model.CodegenSpecificationSource;
import org.qubership.integration.platform.codegen.model.CodegenSystemModel;
import org.qubership.integration.platform.io.model.exportimport.system.OperationProtocol;
import org.qubership.integration.platform.parsers.SpecificationParserException;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphQLCodeGeneratorTest {

    private final GraphQLCodeGenerator generator = createGenerator();

    @Test
    void generatesTheSameUnionWhenMemberTypesAreInACompanionFile() throws Exception {
        String root = """
                type Query { find: SearchResult }
                union SearchResult = Book | Film
                """;
        String members = "type Book { title: String }\ntype Film { title: String }";

        assertEquals(generator.generateCode(model(List.of(source("api.graphql", root + members, true)))),
                generator.generateCode(model(List.of(source("api.graphql", root, true), source("members.graphql", members, false)))));
    }

    @Test
    void generatesTheSameDtosWhenTheDirectiveIsInACompanionFile() throws Exception {
        String root = "type Query { book: Book }\ntype Book { title: String @catalogName }\n";
        String declaration = "directive @catalogName on FIELD_DEFINITION";

        assertEquals(generator.generateCode(model(List.of(source("api.graphql", root + declaration, true)))),
                generator.generateCode(model(List.of(source("api.graphql", root, true), source("directives.graphql", declaration, false)))));
    }

    @Test
    void mergesEnumAndUnionExtensionsFromCompanions() throws Exception {
        var root = source("root.graphql", """
                type Query { results: [Result] }
                type Book { title: String status: Status }
                enum Status { READY }
                union Result = Book
                """, true);
        var companion = source("more.graphql", """
                type Movie { title: String }
                extend enum Status { REFUNDED }
                extend union Result = Movie
                """, false);

        var generated = generator.generateCode(model(List.of(root, companion)));

        assertTrue(generated.entrySet().stream().anyMatch(entry -> entry.getKey().endsWith(".Status")
                && entry.getValue().contains("READY") && entry.getValue().contains("REFUNDED")));
        for (String member : List.of("Book", "Movie")) {
            assertTrue(generated.entrySet().stream().anyMatch(entry -> entry.getKey().endsWith("." + member)
                    && entry.getValue().contains("implements Result")));
        }
    }

    @Test
    void identifiesTheCompanionWithInvalidSdl() {
        var root = source("root.graphql", "type Query { book: Book }", true);
        var companion = source("inventory.graphql", "type Book { title: String", false);

        var error = assertThrows(SpecificationParserException.class,
                () -> generator.generateCode(model(List.of(root, companion))));

        assertTrue(error.getMessage().contains("inventory.graphql"));
        assertTrue(error.getMessage().contains("line 1, column"));
    }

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

    @Test
    void compilesTheFirstSourceFromAReleasedArchiveWithTwoMainSources() throws Exception {
        var payments = source("payments.graphql", """
                type Query { payment: Payment }
                type Payment { amount: Int }
                """, true);
        var refunds = source("refunds.graphql", """
                schema { query: RefundQuery }
                type RefundQuery { refund: Refund }
                type Refund { amount: Int }
                """, true);

        assertEquals(generator.generateCode(model(List.of(payments))),
                generator.generateCode(model(List.of(payments, refunds))));
        assertEquals(generator.generateCode(model(List.of(refunds))),
                generator.generateCode(model(List.of(refunds, payments))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Query", "Mutation", "Subscription"})
    void generatesDtoWithAConventionalNameWhenTheSchemaDeclaresCustomRoots(String dto) throws Exception {
        var root = source("api.graphql", """
                schema { query: ApiQueries mutation: ApiMutations subscription: ApiSubscriptions }
                type ApiQueries { item: %s }
                type ApiMutations { commit: Int }
                type ApiSubscriptions { events: Int }
                """.formatted(dto), true);
        var companion = source("orders.graphql", "type " + dto + " { count: Int }", false);
        var generated = generator.generateCode(model(List.of(root, companion)));
        assertTrue(generated.keySet().stream().anyMatch(name -> name.endsWith("." + dto)),
                () -> "Expected " + dto + " DTO in " + generated.keySet());
    }

    @Test
    void generatesTheQueryRootWhenReturnedByAMutationPayload() throws Exception {
        var root = source("shop.graphql", """
                schema { query: ShopQueries mutation: ShopMutations }
                type ShopQueries { item: Item }
                type ShopMutations { checkout: CheckoutPayload! }
                type Item { id: ID! }
                type CheckoutPayload { item: Item!, query: ShopQueries! }
                """, true);

        var generated = generator.generateCode(model(List.of(root)));

        assertTrue(generated.keySet().stream().anyMatch(name -> name.endsWith(".ShopQueries")),
                () -> "Expected ShopQueries DTO in " + generated.keySet());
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
