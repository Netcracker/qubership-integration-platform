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

package org.qubership.integration.platform.codegen.graphql;

import com.graphql_java_generator.plugin.DocumentParser;
import com.graphql_java_generator.plugin.conf.CommonConfiguration;
import com.graphql_java_generator.plugin.conf.GenerateCodeCommonConfiguration;
import com.graphql_java_generator.plugin.conf.GraphQLConfiguration;
import com.graphql_java_generator.plugin.language.*;
import com.graphql_java_generator.plugin.language.Directive;
import com.graphql_java_generator.plugin.language.DirectiveLocation;
import com.graphql_java_generator.plugin.language.EnumValue;
import com.graphql_java_generator.plugin.language.Field;
import com.graphql_java_generator.plugin.language.Type;
import com.graphql_java_generator.plugin.language.impl.*;
import com.graphql_java_generator.util.GraphqlUtils;
import graphql.language.*;
import graphql.parser.Parser;
import graphql.parser.ParserOptions;
import lombok.Getter;
import lombok.Setter;
import org.qubership.integration.platform.parsers.impl.GraphqlSources;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * This class generates the Java classes, from the documents. These documents are read from the
 * graphql-spring-boot-starter code, in injected here thanks to spring's magic.<BR/>
 * There is no validity check: we trust the information in the Document, as it is read by the GraphQL {@link Parser}.
 * <BR/>
 * The graphQL-java library maps both FieldDefinition and InputValueDefinition in very similar structures, which are
 * actually trees. These structures are too hard too read in a Velocity template, and we need to parse down to a
 * properly structures way for that.
 *
 * @author etienne-sf
 */

@Getter
public abstract class CustomDocumentParser extends DocumentParser {
    @SuppressWarnings("checkstyle:ConstantName")
    private static final Logger logger = LoggerFactory.getLogger(CustomDocumentParser.class);

    protected static final String DEFAULT_QUERY_NAME = "Query";
    protected static final String DEFAULT_MUTATION_NAME = "Mutation";
    protected static final String DEFAULT_SUBSCRIPTION_NAME = "Subscription";

    /**
     * This instance is responsible for providing all the configuration parameter from the project (Maven, Gradle...)
     */
    protected CommonConfiguration configuration;

    /** Various utilities, grouped in a dedicated class */
    protected GraphqlUtils graphqlUtils = new GraphqlUtils();

    /////////////////////////////////////////////////////////////////////////////////////////////
    // Internal attributes for this class

    protected List<Document> documents;

    /** List of all the directives that have been read in the GraphQL schema */
    @Getter
    @Setter
    protected List<Directive> directives = new ArrayList<>();

    /** The Query root operation for this Document */
    @Getter
    @Setter
    protected ObjectType queryType = null;

    /**
     * The Subscription root operation for this Document, if defined (that is: if this schema implements one or more
     * subscriptions)
     */
    @Getter
    @Setter
    protected ObjectType subscriptionType = null;

    /**
     * The Mutation root operation for this Document, if defined (that is: if this schema implements one or more
     * mutations)
     */
    @Getter
    @Setter
    protected ObjectType mutationType = null;

    /**
     * All the {@link ObjectType} which have been read during the reading of the documents
     */
    @Getter
    @Setter
    List<ObjectType> objectTypes = new ArrayList<>();

    /**
     * We store all the found object extensions (extend GraphQL keyword), to manage them once all object definitions
     * have been read
     */
    protected List<ObjectTypeExtensionDefinition> objectTypeExtensionDefinitions = new ArrayList<>();

    /**
     * All the {@link InterfaceTypeDefinition} which have been read during the reading of the documents
     */
    @Getter
    @Setter
    protected List<InterfaceType> interfaceTypes = new ArrayList<>();

    /**
     * All the {@link UnionTypeDefinition} which have been read during the reading of the documents
     */
    @Getter
    @Setter
    protected List<UnionType> unionTypes = new ArrayList<>();

    /** All the {@link ObjectType} which have been read during the reading of the documents */
    @Getter
    @Setter
    protected List<EnumType> enumTypes = new ArrayList<>();

    /**
     * maps for all scalers, when they are mandatory. The key is the type name. The value is the class to use in the
     * java code
     */
    @Setter
    protected List<ScalarType> scalarTypes = new ArrayList<>();

    /** All the {@link CustomScalarType} which have been read during the reading of the documents */
    protected List<CustomScalarType> customScalars = new ArrayList<>();

    /**
     * All the {@link Type}s that have been parsed, added by the default scalars. So it contains the query, the mutation
     * (if defined), the subscription (if defined), the types, the input types, all the scalars (including the default
     * ones), the interfaces, the unions and the enums
     */
    @Getter
    @Setter
    protected Map<String, Type> types = new HashMap<>();

    public CustomDocumentParser(CommonConfiguration configuration) {
        this.configuration = configuration;

        logger.debug("Starting DocumentParser's PostConstrut intialization");

        //////////////////////////////////////////////////////////////////////////////////////////
        // Add of all GraphQL scalars: standard and customs depending on the use case
        initScalarTypes(UUID.class);

        //////////////////////////////////////////////////////////////////////////////////////////
        // Add of all GraphQL standard directives
        //
        // @skip
        DirectiveImpl skip = new DirectiveImpl();
        skip.setName("skip");
        skip.getArguments()
                .add(FieldImpl.builder().name("if")
                        .fieldTypeAST(FieldTypeAST.builder().graphQLTypeSimpleName("Boolean").mandatory(true).build())//
                        .build());
        skip.getDirectiveLocations().add(DirectiveLocation.FIELD);
        skip.getDirectiveLocations().add(DirectiveLocation.FRAGMENT_SPREAD);
        skip.getDirectiveLocations().add(DirectiveLocation.INLINE_FRAGMENT);
        skip.setStandard(true);
        directives.add(skip);
        //
        // @include
        DirectiveImpl include = new DirectiveImpl();
        include.setName("include");
        include.getArguments()
                .add(FieldImpl.builder().name("if")
                        .fieldTypeAST(FieldTypeAST.builder().graphQLTypeSimpleName("Boolean").mandatory(true).build())//
                        .build());
        include.getDirectiveLocations().add(DirectiveLocation.FIELD);
        include.getDirectiveLocations().add(DirectiveLocation.FRAGMENT_SPREAD);
        include.getDirectiveLocations().add(DirectiveLocation.INLINE_FRAGMENT);
        include.setStandard(true);
        directives.add(include);
        //
        // @defer
        DirectiveImpl defer = new DirectiveImpl();
        defer.setName("defer");
        defer.getArguments()
                .add(FieldImpl.builder().name("if")
                        .fieldTypeAST(FieldTypeAST.builder().graphQLTypeSimpleName("Boolean").mandatory(true).build())//
                        .build());
        defer.getDirectiveLocations().add(DirectiveLocation.FIELD);
        defer.setStandard(true);
        directives.add(defer);
        //
        // @deprecated
        DirectiveImpl deprecated = new DirectiveImpl();
        deprecated.setName("deprecated");
        deprecated.getArguments()
                .add(FieldImpl.builder().name("reason")
                        .fieldTypeAST(FieldTypeAST.builder().graphQLTypeSimpleName("String").build())
                        .defaultValue(new StringValue("No longer supported")).build());
        deprecated.getDirectiveLocations().add(DirectiveLocation.FIELD_DEFINITION);
        deprecated.getDirectiveLocations().add(DirectiveLocation.ENUM_VALUE);
        deprecated.setStandard(true);
        directives.add(deprecated);

        logger.debug("Finished DocumentParser's PostConstrut intialization");

    }

    /**
     * This method initializes the {@link #scalarTypes} list. This list depends on the use case
     *
     * @param IDclass
     *
     */
    @SuppressWarnings("checkstyle:ParameterName")
    protected void initScalarTypes(Class<?> IDclass) {
        scalarTypes.add(new ScalarType("Boolean", "java.lang", "Boolean", configuration, this));
        // GraphQL Float is a double precision number
        scalarTypes.add(new ScalarType("Float", "java.lang", "Double", configuration, this));
        // By default, we use the UUID type for the ID GraphQL type
        scalarTypes.add(
                new ScalarType("ID", IDclass.getPackage().getName(), IDclass.getSimpleName(), configuration, this));
        scalarTypes.add(new ScalarType("Int", "java.lang", "Integer", configuration, this));
        scalarTypes.add(new ScalarType("String", "java.lang", "String", configuration, this));
    }

    /**
     * The main method of the class: it graphqlUtils.executes the generation of the given documents
     *
     * @return count
     * @throws IOException
     *      When an error occurs, during the parsing of the GraphQL schemas
     */
    public int parseDocuments() throws IOException {
        logger.debug("Starting documents parsing");

        // Configuration of the GraphQL schema parser, from the project configuration
        ParserOptions newDefault = ParserOptions.newParserOptions().maxTokens(configuration.getMaxTokens()).build();
        ParserOptions.setDefaultParserOptions(newDefault);

        parseDefinitions(documents);

        logger.debug("Documents have been parsed. Executing internal finalizations");

        // Let's finalize some "details":

        // Init the list of the object implementing each interface. This is done last, when all objects has been read by
        // the plugin.
        logger.debug("Init list of interface implementations");
        initListOfInterfaceImplementations();
        // The types Map allows to retrieve easily a Type from its name
        logger.debug("Fill type map");
        fillTypesMap();
        // Manage ObjectTypeExtensionDefinition: add the extension to the object they belong to
        manageObjectTypeExtensionDefinition();

        // We're done
        int nbClasses = objectTypes.size() + enumTypes.size() + interfaceTypes.size();
        logger.debug(documents.size() + " document(s) parsed (" + nbClasses + ")");
        return nbClasses;
    }

    /**
     * Generates the target classes for the given GraphQL schema definition
     *
     * @param document
     */
    public void parseOneDocument(Document document) {
        parseDefinitions(List.of(document));
    }

    private void parseDefinitions(List<Document> sourceDocuments) {
        Map<String, String> roots = GraphqlSources.operationRootTypes(sourceDocuments);
        List<Definition<?>> definitions = new ArrayList<>();
        sourceDocuments.forEach(document -> document.getDefinitions().forEach(definitions::add));
        // Resolve directives from every source before reading the types that use them.
        definitions.stream().filter(n -> (n instanceof DirectiveDefinition))
                .forEach(node -> directives.add(readDirectiveDefinition((DirectiveDefinition) node)));
        Map<String, List<InputObjectTypeExtensionDefinition>> inputExtensions = extensions(definitions, InputObjectTypeExtensionDefinition.class);
        Map<String, List<InterfaceTypeExtensionDefinition>> interfaceExtensions = extensions(definitions, InterfaceTypeExtensionDefinition.class);
        Map<String, List<EnumTypeExtensionDefinition>> enumExtensions = extensions(definitions, EnumTypeExtensionDefinition.class);
        Map<String, List<UnionTypeExtensionDefinition>> unionExtensions = extensions(definitions, UnionTypeExtensionDefinition.class);

        logger.debug("Reading node definitions");
        for (Definition<?> node : definitions) {
            if (node instanceof DirectiveDefinition || node instanceof EnumTypeExtensionDefinition
                    || node instanceof InputObjectTypeExtensionDefinition || node instanceof InterfaceTypeExtensionDefinition) {
                continue;
            }
            if (node instanceof EnumTypeDefinition definition) {
                enumTypes.add(readEnumType(extendEnum(definition, enumExtensions.getOrDefault(definition.getName(), List.of()))));
            } else
                    // input object
                    if (node instanceof InputObjectTypeDefinition input) {
                        objectTypes.add(readInputObjectType(extendInput(input, inputExtensions.getOrDefault(input.getName(), List.of()))));
                    } else
                        // interface
                        if (node instanceof InterfaceTypeDefinition type) {
                            interfaceTypes.add(readInterfaceType(extendInterface(type, interfaceExtensions.getOrDefault(type.getName(), List.of()))));
                        } else
                            // extend object
                            if (node instanceof ObjectTypeExtensionDefinition) {
                                // ObjectTypeExtensionDefinition is a subclass of ObjectTypeDefinition, so we need to check it first.
                                //
                                // No action here: we'll manage all the object extensions once all object definitions have been read
                                objectTypeExtensionDefinitions.add((ObjectTypeExtensionDefinition) node);
                            } else
                                // object
                                if (node instanceof ObjectTypeDefinition) {
                                    // Let's check what kind of ObjectDefinition we have
                                    String name = ((ObjectTypeDefinition) node).getName();
                                    if (name.equals(roots.get("query"))) {
                                        // We first read the object type, that'll go to the main package
                                        ObjectType o = readObjectTypeDefinition((ObjectTypeDefinition) node);
                                        o.setRequestType("query");
                                        objectTypes.add(o);
                                        // Then we read the query, that'll go in the util subpackage: its imports are different
                                        if (queryType != null) {
                                            throw new RuntimeException(
                                                    "Error while reading the query '" + ((ObjectTypeDefinition) node).getName()
                                                            + "'. A Query root operation has already been read, with name'"
                                                            + queryType.getName() + "'");
                                        }
                                        queryType = o;
                                    } else if (name.equals(roots.get("mutation"))) {
                                        // We first read the object type, that'll go to the main package
                                        ObjectType o = readObjectTypeDefinition((ObjectTypeDefinition) node);
                                        o.setRequestType("mutation");
                                        objectTypes.add(o);
                                        // Then we read the mutation, that'll go in the util subpackage: its imports are different
                                        if (mutationType != null) {
                                            throw new RuntimeException(
                                                    "Error while reading the mutation '" + ((ObjectTypeDefinition) node).getName()
                                                            + "'. A Mutation root operation has already been read, with name'"
                                                            + mutationType.getName() + "'");
                                        }
                                        mutationType = o;
                                    } else if (name.equals(roots.get("subscription"))) {
                                        // We first read the object type, that'll go to the main package
                                        ObjectType o = readObjectTypeDefinition((ObjectTypeDefinition) node);
                                        o.setRequestType("subscription");
                                        objectTypes.add(o);
                                        // Then we read the subscription, that'll go in the util subpackage: its imports are different
                                        if (subscriptionType != null) {
                                            throw new RuntimeException(
                                                    "Error while reading the subscription '" + ((ObjectTypeDefinition) node).getName()
                                                            + "'. A Subscription root operation has already been read, with name'"
                                                            + subscriptionType.getName() + "'");
                                        }
                                        subscriptionType = o;
                                    } else {
                                        objectTypes.add(readObjectTypeDefinition((ObjectTypeDefinition) node));
                                    }
                                } else
                                    // scalar extension
                                    if (node instanceof ScalarTypeExtensionDefinition) {
                                        readScalarExtensionType((ScalarTypeExtensionDefinition) node);
                                    } else
                                        // scalar
                                        if (node instanceof ScalarTypeDefinition) {
                                            // Custom scalars implementation must be provided by the configuration. We just check that it's OK.
                                            readCustomScalarType((ScalarTypeDefinition) node);
                                        } else
                                            // schema
                                            if (node instanceof SchemaDefinition) {
                                                // No action, we already parsed it
                                            } else
                                                // union
                                                if (node instanceof UnionTypeDefinition) {
                                                    // Unions are read latter, once all GraphQL types have been parsed
                                                } else {
                                                    logger.warn("Non managed node type: " + node.getClass().getName());
                                                }
        } // for

        // Once all Types have been properly read, we can read the union types
        logger.debug("Reading union definitions");
        definitions.stream().filter(UnionTypeDefinition.class::isInstance)
                .filter(definition -> !(definition instanceof UnionTypeExtensionDefinition))
                .map(UnionTypeDefinition.class::cast)
                .map(definition -> extendUnion(definition, unionExtensions.getOrDefault(definition.getName(), List.of())))
                .forEach(definition -> unionTypes.add(readUnionType(definition)));
    }

    private static <T extends NamedNode<?>> Map<String, List<T>> extensions(List<Definition<?>> definitions, Class<T> type) {
        return definitions.stream().filter(type::isInstance).map(type::cast).collect(Collectors.groupingBy(NamedNode::getName));
    }

    private static InputObjectTypeDefinition extendInput(InputObjectTypeDefinition base,
                                                         List<InputObjectTypeExtensionDefinition> extensions) {
        if (extensions.isEmpty()) {
            return base;
        }
        List<InputValueDefinition> fields = new ArrayList<>(base.getInputValueDefinitions());
        List<graphql.language.Directive> directives = new ArrayList<>(base.getDirectives());
        for (InputObjectTypeExtensionDefinition extension : extensions) {
            fields.addAll(extension.getInputValueDefinitions());
            directives.addAll(extension.getDirectives());
        }
        return base.transform(builder -> builder.inputValueDefinitions(fields).directives(directives));
    }

    private static InterfaceTypeDefinition extendInterface(InterfaceTypeDefinition base,
                                                           List<InterfaceTypeExtensionDefinition> extensions) {
        if (extensions.isEmpty()) {
            return base;
        }
        List<FieldDefinition> fields = new ArrayList<>(base.getFieldDefinitions());
        List<graphql.language.Type> parents = new ArrayList<>(base.getImplements());
        List<graphql.language.Directive> directives = new ArrayList<>(base.getDirectives());
        for (InterfaceTypeExtensionDefinition extension : extensions) {
            fields.addAll(extension.getFieldDefinitions());
            parents.addAll(extension.getImplements());
            directives.addAll(extension.getDirectives());
        }
        return base.transform(builder -> builder.definitions(fields).implementz(parents).directives(directives));
    }

    private static EnumTypeDefinition extendEnum(EnumTypeDefinition base, List<EnumTypeExtensionDefinition> extensions) {
        if (extensions.isEmpty()) {
            return base;
        }
        List<EnumValueDefinition> values = new ArrayList<>(base.getEnumValueDefinitions());
        List<graphql.language.Directive> directives = new ArrayList<>(base.getDirectives());
        for (EnumTypeExtensionDefinition extension : extensions) {
            values.addAll(extension.getEnumValueDefinitions());
            directives.addAll(extension.getDirectives());
        }
        return base.transform(builder -> builder.enumValueDefinitions(values).directives(directives));
    }

    private static UnionTypeDefinition extendUnion(UnionTypeDefinition base, List<UnionTypeExtensionDefinition> extensions) {
        if (extensions.isEmpty()) {
            return base;
        }
        List<graphql.language.Type> members = new ArrayList<>(base.getMemberTypes());
        List<graphql.language.Directive> directives = new ArrayList<>(base.getDirectives());
        for (UnionTypeExtensionDefinition extension : extensions) {
            members.addAll(extension.getMemberTypes());
            directives.addAll(extension.getDirectives());
        }
        return base.transform(builder -> builder.memberTypes(members).directives(directives));
    }

    /**
     * Fill the {@link #types} map, from all the types (object, interface, enum, scalars) that are valid for this
     * schema. This allow to get the properties from their type, as only their type's name is known when parsing the
     * schema.
     */
    public void fillTypesMap() {
        // Directive are directly added to the types map.
        // TODO remove this method, and add each type in the types map as it is read

        scalarTypes.stream().forEach(s -> types.put(s.getName(), s));
        objectTypes.stream().forEach(o -> types.put(o.getName(), o));
        interfaceTypes.stream().forEach(i -> types.put(i.getName(), i));
        unionTypes.stream().forEach(u -> types.put(u.getName(), u));
        enumTypes.stream().forEach(e -> types.put(e.getName(), e));
    }

    /**
     * Reads a directive definition, and stores its informations into the {@link DirectiveImpl} for further processing
     *
     * @param node
     * @return
     */
    public Directive readDirectiveDefinition(DirectiveDefinition node) {
        DirectiveImpl directive = new DirectiveImpl();

        directive.setName(node.getName());

        // Let's read all its input parameters
        directive.setArguments(node.getInputValueDefinitions().stream().map(this::readFieldTypeDefinition)
                .collect(Collectors.toList()));

        // Let's store its comments
        directive.setComments(node.getComments());

        // and all its locations
        for (graphql.language.DirectiveLocation dl : node.getDirectiveLocations()) {
            DirectiveLocation dirLoc = DirectiveLocation.valueOf(DirectiveLocation.class, dl.getName());
            directive.getDirectiveLocations().add(dirLoc);
        }

        return directive;
    }

    public Directive getDirectiveDefinition(String name) {
        for (Directive d : directives) {
            if (d.getName().equals(name)) {
                return d;
            }
        }
        // Oups, not found!
        throw new RuntimeException("The directive named '" + name + "' could not be found");

    }

    /**
     * Reads a GraphQL directive that has been applied to an item of the GraphQL schema. The relevant directive
     * definition should already have been read before (see {@link #readDirectiveDefinition(DirectiveDefinition)}).
     *
     * @param directives
     * @return
     */
    List<AppliedDirective> readAppliedDirectives(List<graphql.language.Directive> directives) {
        List<AppliedDirective> ret = new ArrayList<>();

        if (directives != null) {
            for (graphql.language.Directive nodeDirective : directives) {
                AppliedDirectiveImpl d = new AppliedDirectiveImpl();
                d.setDirective(getDirectiveDefinition(nodeDirective.getName()));
                // Let's read its arguments
                if (nodeDirective.getArguments() != null) {
                    for (Argument a : nodeDirective.getArguments()) {
                        // We store the graphql.language.Value as we receive it. We may not have parsed the relevant
                        // Object to check its field, and obviously, we can"t instanciate any object or enum yet, as we
                        // dont't even generated any code.
                        d.getArgumentValues().put(a.getName(), a.getValue());
                    }
                }
                ret.add(d);
            } // for
        } // if

        return ret;
    }

    /**
     * @param schemaDef
     * @param queryObjectNames
     * @param mutationObjectNames
     * @param subscriptionObjectNames
     *
     */
    public void readSchemaDefinition(SchemaDefinition schemaDef, List<String> queryObjectNames,
                                     List<String> mutationObjectNames, List<String> subscriptionObjectNames) {

        for (OperationTypeDefinition opDef : schemaDef.getOperationTypeDefinitions()) {
            TypeName type = opDef.getTypeName();
            switch (opDef.getName()) {
                case "query":
                    queryObjectNames.add(type.getName());
                    break;
                case "mutation":
                    mutationObjectNames.add(type.getName());
                    break;
                case "subscription":
                    subscriptionObjectNames.add(type.getName());
                    break;
                default:
                    throw new RuntimeException(
                            "Unexpected OperationTypeDefinition while reading schema: " + opDef.getName());
            } // switch
        } // for
    }

    /**
     * Read an object type from its GraphQL definition
     *
     * @param node
     * @return
     */
    public ObjectType readObjectTypeDefinition(ObjectTypeDefinition node) {
        ObjectType objectType = new ObjectType(node.getName(), configuration, this);
        return addObjectTypeDefinition(objectType, node);
    }

    /**
     * Manages all the extensions found in the read {@link Document}s, and them to the relevant object(s)
     */
    void manageObjectTypeExtensionDefinition() {
        for (ObjectTypeExtensionDefinition node : objectTypeExtensionDefinitions) {
            ObjectType objectType = (ObjectType) getType(node.getName());
            addObjectTypeDefinition(objectType, node);
        }
    }

    /**
     * @param objectType
     *            The Object Type Definition in which the node properties must be stored. It should be null when reading
     *            a {@link ObjectTypeDefinition}, so that a new {@link ObjectType} is returned. And not null for
     *            {@link ObjectTypeExtensionDefinition}, so that the read properties are added to the already existing
     *            {@link ObjectType}.
     * @param node
     * @return
     */
    @SuppressWarnings("rawtypes")
    private ObjectType addObjectTypeDefinition(final ObjectType objectType, ObjectTypeDefinition node) {
        objectType.setAppliedDirectives(readAppliedDirectives(node.getDirectives()));

        // Let's read all its fields
        objectType.getFields().addAll(node.getFieldDefinitions().stream().map(def -> readField(def, objectType))
                .collect(Collectors.toList()));

        // Let's store its comments
        objectType.setComments(node.getComments());

        // Let's read all the interfaces this object implements
        for (graphql.language.Type type : node.getImplements()) {
            if (type instanceof TypeName) {
                objectType.getImplementz().add(((TypeName) type).getName());
            } else if (type instanceof graphql.language.EnumValue) {
                objectType.getImplementz().add(((graphql.language.EnumValue) type).getName());
            } else {
                throw new RuntimeException("Non managed object type '" + type.getClass().getName()
                        + "' when listing implementations for the object '" + node.getName() + "'");
            }
        } // for

        return objectType;
    }

    /**
     * Read an input object type from its GraphQL definition
     *
     * @param node
     * @return
     */
    ObjectType readInputObjectType(InputObjectTypeDefinition node) {

        ObjectType objectType = new ObjectType(node.getName(), configuration, this);
        objectType.setInputType(true);

        objectType.setAppliedDirectives(readAppliedDirectives(node.getDirectives()));

        // Let's store its comments
        objectType.setComments(node.getComments());

        // Let's read all its fields
        for (InputValueDefinition def : node.getInputValueDefinitions()) {
            FieldImpl field = readFieldTypeDefinition(def);
            field.setOwningType(objectType);

            objectType.getFields().add(field);
        }

        return objectType;
    }

    /**
     * Read an interface type from its GraphQL definition.<BR/>
     * This method doesn't add the interface annotations, as the client annotations needs to know all types that
     * implement this interface.
     *
     * @param node
     * @return
     */
    @SuppressWarnings("rawtypes")
    InterfaceType readInterfaceType(InterfaceTypeDefinition node) {
        // Let's check if it's a real object, or part of a schema (query, subscription,
        // mutation) definition

        InterfaceType interfaceType = new InterfaceType(node.getName(), configuration, this);

        interfaceType.setAppliedDirectives(readAppliedDirectives(node.getDirectives()));

        // Let's store its comments
        interfaceType.setComments(node.getComments());

        // Let's read all its fields
        interfaceType.setFields(node.getFieldDefinitions().stream().map(def -> readField(def, interfaceType))
                .collect(Collectors.toList()));

        // Let's read all the interfaces that this one implements
        for (graphql.language.Type type : node.getImplements()) {
            if (type instanceof TypeName) {
                interfaceType.getImplementz().add(((TypeName) type).getName());
            } else {
                throw new RuntimeException("Non managed object type '" + type.getClass().getName()
                        + "' when listing implementations for the object '" + node.getName() + "'");
            }
        } // for

        return interfaceType;
    }

    /**
     * Read an union type from its GraphQL definition
     *
     * @param node
     * @return
     */
    UnionType readUnionType(UnionTypeDefinition node) {
        UnionType unionType = new UnionType(node.getName(), configuration, this);
        unionType.setAppliedDirectives(readAppliedDirectives(node.getDirectives()));

        // Let's store its comments
        unionType.setComments(node.getComments());

        for (graphql.language.Type<?> memberType : node.getMemberTypes()) {
            String memberTypeName = (String) graphqlUtils.invokeMethod("getName", memberType);

            // We can not use getType yet, as the type list is not filled.
            ObjectType type = null;
            for (ObjectType ot : objectTypes) {
                if (ot.getName().equals(memberTypeName)) {
                    type = ot;
                    break;
                }
            }
            if (type == null) {
                throw new RuntimeException("Could not find the ObjectType named '" + memberTypeName + "'");
            }

            type.getMemberOfUnions().add(unionType);
            type.getImplementz().add(unionType.getName());
            unionType.getMemberTypes().add(type);
        }

        return unionType;
    }

    /**
     * Reads a GraphQL Custom Scalar, from its definition. This method checks that the CustomScalar has already been
     * defined, in the plugin configuration.
     *
     * @param node
     *            The {@link CustomScalarType} that represents this Custom Scalar
     * @return
     */
    ScalarType readScalarExtensionType(ScalarTypeExtensionDefinition node) {
        String name = node.getName();

        // The current node is an extension of a GraphQL scalar. We must find the entry in the scalar list, to replace
        // it by the scalar extension definition
        boolean found = false;
        ScalarType scalarType = null;
        for (ScalarType t : scalarTypes) {
            if (t.getName().equals(name)) {
                found = true;
                scalarType = t;
            }
        } // for
        if (!found) {
            throw new RuntimeException(
                    "[Internal error] The '" + name + "' scalar definition was not properly initialized");
        }

        ScalarType scalarExtensionType = new ScalarType(name, scalarType.getPackageName(),
                scalarType.getClassSimpleName(), configuration, this);
        scalarExtensionType.setAppliedDirectives(readAppliedDirectives(node.getDirectives()));
        scalarExtensionType.setComments(node.getComments());

        // We replace the definition for the original GraphQL scalar by this one
        scalarTypes.remove(scalarType);
        scalarTypes.add(scalarExtensionType);

        return scalarExtensionType;
    }

    /**
     * Reads a GraphQL Custom Scalar, from its definition. This method checks that the CustomScalar has already been
     * defined, in the plugin configuration.
     *
     * @param node
     *            The {@link CustomScalarType} that represents this Custom Scalar
     * @return
     */
    CustomScalarType readCustomScalarType(ScalarTypeDefinition node) {
        String name = node.getName();

        CustomScalarType customScalarType = getCustomScalarType(name);
        customScalarType.setAppliedDirectives(readAppliedDirectives(node.getDirectives()));

        // Let's store its comments
        customScalarType.setComments(node.getComments());

        return customScalarType;
    }

    /**
     * This method retrieves the definition for the given Custom Scalar.
     *
     * @param name
     * @return
     */
    protected abstract CustomScalarType getCustomScalarType(String name);

    /**
     * Reads an enum definition, and create the relevant {@link EnumType}
     *
     * @param node
     * @return
     */
    public EnumType readEnumType(EnumTypeDefinition node) {
        EnumType enumType = new EnumType(node.getName(), configuration, this);

        enumType.setAppliedDirectives(readAppliedDirectives(node.getDirectives()));

        // Let's store its comments
        enumType.setComments(node.getComments());

        for (EnumValueDefinition enumValDef : node.getEnumValueDefinitions()) {
            EnumValue val = EnumValueImpl.builder().name(enumValDef.getName())
                    .appliedDirectives(readAppliedDirectives(enumValDef.getDirectives())).build();
            enumType.getValues().add(val);
        } // for

        return enumType;
    }

    /**
     * Reads one GraphQL {@link FieldDefinition}, and maps it into a {@link Field}.
     *
     * @param fieldDef
     * @param owningType
     *            The type which contains this field
     * @return
     */
    Field readField(FieldDefinition fieldDef, Type owningType) {

        FieldImpl field = readFieldTypeDefinition(fieldDef);
        field.setOwningType(owningType);

        // Let's read all its input parameters
        field.setInputParameters(fieldDef.getInputValueDefinitions().stream().map(this::readFieldTypeDefinition)
                .collect(Collectors.toList()));

        // Let's store its comments
        field.setComments(fieldDef.getComments());

        return field;
    }

    /**
     * Reads a field, which can be either a GraphQL {@link FieldDefinition} or an {@link InputValueDefinition}, and maps
     * it into a {@link Field}. The graphQL-java library maps both FieldDefinition and InputValueDefinition in very
     * similar structures, which are actually trees. These structures are too hard too read in a Velocity template, and
     * we need to parse down to a properly structures way for that.
     *
     * @param fieldDef
     * @return
     */
    @SuppressWarnings("unchecked")
    FieldImpl readFieldTypeDefinition(AbstractNode<?> fieldDef) {
        FieldImpl field = FieldImpl.builder().documentParser(this).build();

        field.setName((String) graphqlUtils.invokeMethod("getName", fieldDef));
        field.setAppliedDirectives(readAppliedDirectives(
                (List<graphql.language.Directive>) graphqlUtils.invokeMethod("getDirectives", fieldDef)));

        field.setFieldTypeAST(readFieldTypeAST(graphqlUtils.invokeMethod("getType", fieldDef)));

        // For InputValueDefinition, we may have a default value
        if (fieldDef instanceof InputValueDefinition) {
            field.setDefaultValue(((InputValueDefinition) fieldDef).getDefaultValue());
        }

        return field;

    }

    FieldTypeAST readFieldTypeAST(Object fieldDef) {
        if (fieldDef instanceof TypeName) {
            TypeName typeName = (TypeName) fieldDef;
            FieldTypeAST ret = new FieldTypeAST(typeName.getName());
            ret.setListDepth(0);
            return ret;
        } else if (fieldDef instanceof ListType) {
            // This node contains a list. Let's recurse one.
            ListType node = (ListType) fieldDef;
            FieldTypeAST listItemTypeAST = readFieldTypeAST(node.getType());
            // We return a list of the read subnode.
            FieldTypeAST fieldTypeAST = new FieldTypeAST();
            fieldTypeAST.setListDepth(listItemTypeAST.getListDepth() + 1);
            fieldTypeAST.setListItemFieldTypeAST(listItemTypeAST);
            fieldTypeAST.setItemMandatory(node.getChildren().get(0) instanceof NonNullType);
            return fieldTypeAST;
        } else if (fieldDef instanceof NonNullType) {
            // Let's recurse in the AST for this mandatory type
            NonNullType subNode = (NonNullType) fieldDef;
            FieldTypeAST fieldTypeAST = readFieldTypeAST(subNode.getType());
            // The type is mandatory
            fieldTypeAST.setMandatory(true);
            return fieldTypeAST;
        } else {
            throw new RuntimeException("Non managed fieldDef: " + fieldDef.getClass().getName());
        }

    }

    /**
     * A utility method, which maps an object type to the class full name of the Java class which will be generated for
     * this object type. This utility method is based on the {@link GraphQLConfiguration#getPackageName()} plugin
     * attribute, available in this class
     *
     * @param name
     */
    String getGeneratedFieldFullClassName(String name) {
        return ((GenerateCodeCommonConfiguration) configuration).getPackageName() + "." + name;
    }

    /**
     * Returns the type for the given name
     *
     * @param typeName
     * @return The found type, or null if the type is not found and throwExceptionIfNotFound is false
     * @throws RuntimeException
     *             if the type could not be found
     * @See {@link #getType(String, boolean)}
     */
    public Type getType(String typeName) {
        return getType(typeName, true);
    }

    /**
     * Returns the type for the given name
     *
     * @param typeName
     * @param throwExceptionIfNotFound
     *            If true, a {@link RuntimeException} is thrown when the type is not found. If false and the type is not
     *            found, null is returned.
     * @return The found type, or null if the type is not found and throwExceptionIfNotFound is false
     * @throws RuntimeException
     *             if <I>throwExceptionIfNotFound</I> is true and the type could not be found
     */
    public Type getType(String typeName, boolean throwExceptionIfNotFound) {
        Type ret = types.get(typeName);
        if (throwExceptionIfNotFound && ret == null) {
            throw new RuntimeException("The type named '" + typeName + "' could not be found");
        }
        return ret;
    }

    /**
     * For each interface, identify the list of object types which implements it. This is done last, when all objects
     * has been read by the plugin. .
     *
     * @see InterfaceType#getImplementingTypes()
     */
    void initListOfInterfaceImplementations() {
        for (InterfaceType interfaceType : interfaceTypes) {
            Stream.concat(objectTypes.stream(), interfaceTypes.stream()).forEach((o) -> {
                if (o.getImplementz().contains(interfaceType.getName())) {
                    // This object implements the current interface we're looping in.
                    interfaceType.getImplementingTypes().add(o);
                }
            });
        } // for
    }

    /**
     * Returns the name of the package for utility classes.<BR/>
     *
     * @return
     */
    protected String getUtilPackageName() {
        return ((GenerateCodeCommonConfiguration) configuration).getPackageName();
    }

}
