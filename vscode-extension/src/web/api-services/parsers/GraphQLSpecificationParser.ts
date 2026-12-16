import {
  DefinitionNode,
  DocumentNode,
  FieldDefinitionNode,
  GraphQLError,
  Kind,
  ObjectTypeDefinitionNode,
  Source,
  parse,
  print,
} from "graphql";
import { GraphQLData, GraphQLType } from "./parserTypes";

export class GraphQLSpecificationParser {
  static async parseGraphQLContent(
    content: string,
    path?: string,
  ): Promise<GraphQLData> {
    const document = this.parseGraphQLSource(content, path);
    return this.buildGraphQLData(document);
  }

  static async parseGraphQLDocuments(
    documents: Array<{ path: string; content: string }>,
  ): Promise<GraphQLData> {
    const parsedDocs = documents.map((doc) =>
      this.parseGraphQLSource(doc.content, doc.path),
    );
    const combined: DocumentNode = {
      kind: Kind.DOCUMENT,
      definitions: parsedDocs.flatMap((doc) => doc.definitions),
    };
    return this.buildGraphQLData(combined);
  }

  private static parseGraphQLSource(
    content: string,
    path?: string,
  ): DocumentNode {
    try {
      return path ? parse(new Source(content, path)) : parse(content);
    } catch (error) {
      if (path && error instanceof GraphQLError) {
        const location = error.locations?.[0];
        const position = location
          ? ` at line ${location.line}, column ${location.column}`
          : "";
        throw new Error(
          `Invalid GraphQL SDL in "${path}"${position}: ${error.message}`,
        );
      }
      throw error;
    }
  }

  private static buildGraphQLData(document: DocumentNode): GraphQLData {
    const schema = this.extractSchemaSDL(document);
    const rootTypes = this.resolveRootTypes(document);
    const operations = this.collectOperations(document, rootTypes);
    const types = this.collectObjectTypes(document, Object.values(rootTypes));
    const scalars = this.collectScalars(document);

    return {
      type: "GRAPHQL",
      schema,
      ...operations,
      types,
      scalars,
    };
  }

  static createOperationsFromGraphQL(
    graphqlData: GraphQLData,
    specificationId: string,
    options?: { uniqueOperationIds?: boolean },
  ): any[] {
    const ids = new Set<string>();
    const uniqueOperationIds = options?.uniqueOperationIds ?? false;
    return OPERATION_TYPES.flatMap((method) =>
      (graphqlData[ROOT_TYPES[method].field] ?? []).map((operation) => {
        const preferredId = `${specificationId}-${operation.name}`;
        let id = preferredId;
        if (uniqueOperationIds) {
          let suffix = 1;
          while (ids.has(id)) {
            id = `${preferredId}-${suffix}`;
            suffix++;
          }
          ids.add(id);
        }
        return {
          id,
          name: operation.name,
          method,
          path: operation.name,
          operationType: method,
          sdl: operation.sdl,
          specification: { operation: operation.sdl },
        };
      }),
    );
  }

  static selectArchiveRoot(
    documents: Array<{ path: string; content: string }>,
  ): string {
    return this.prepareArchive(documents).path;
  }

  static prepareArchive(documents: Array<{ path: string; content: string }>) {
    const sorted = [...documents].sort((a, b) => a.path.localeCompare(b.path));
    const parsedDocs = sorted.map((doc) => ({
      path: doc.path,
      document: this.parseGraphQLSource(doc.content, doc.path),
    }));

    const combinedDoc: DocumentNode = {
      kind: Kind.DOCUMENT,
      definitions: parsedDocs.flatMap(({ document }) => document.definitions),
    };
    const archive = (path: string) => ({ path, data: this.buildGraphQLData(combinedDoc) });
    const rootTypes = this.resolveRootTypes(combinedDoc);
    const rootTypeNames = new Set(
      Object.values(rootTypes).filter((name): name is string => Boolean(name)),
    );

    const schemaDefiners: string[] = [];
    const rootTypeDefiners = new Map<string, string[]>();

    for (const { path, document } of parsedDocs) {
      for (const definition of document.definitions) {
        if (definition.kind === Kind.SCHEMA_DEFINITION) {
          schemaDefiners.push(path);
        } else if (
          definition.kind === Kind.OBJECT_TYPE_DEFINITION &&
          rootTypeNames.has(definition.name.value)
        ) {
          const list = rootTypeDefiners.get(definition.name.value) ?? [];
          if (!list.includes(path)) {
            list.push(path);
          }
          rootTypeDefiners.set(definition.name.value, list);
        }
      }
    }

    if (schemaDefiners.length > 1) {
      throw new Error(
        `The ZIP archive contains more than one GraphQL schema definition (${[...new Set(schemaDefiners)].join(", ")}). Use one schema definition per API, or upload each schema and its dependencies in a separate ZIP archive.`,
      );
    }
    for (const [type, definers] of rootTypeDefiners) {
      if (definers.length > 1) {
        throw new Error(
          `GraphQL root object type "${type}" is defined in multiple files (${definers.join(", ")}). To use one schema, keep one type definition and use "extend type ${type}" in the other files. To use separate schemas, upload each one and its dependencies in a separate ZIP archive.`,
        );
      }
    }

    if (schemaDefiners.length === 1) {
      return archive(schemaDefiners[0]);
    }
    for (const method of OPERATION_TYPES) {
      const rootType = rootTypes[method];
      const root = rootType && rootTypeDefiners.get(rootType)?.[0];
      if (root) {
        return archive(root);
      }
    }
    return archive(sorted[0].path);
  }

  static readOperationPaths(content: string): Map<string, Map<string, string>> {
    const document = parse(content);
    const fields = this.collectOperations(document, this.resolveRootTypes(document));
    return new Map(OPERATION_TYPES.map((method) => [
      method,
      new Map(fields[ROOT_TYPES[method].field].map(({ name, sdl }) => [name, sdl])),
    ]));
  }

  private static extractSchemaSDL(document: DocumentNode): string {
    const typeDefs = document.definitions.filter(
      (definition) =>
        definition.kind === Kind.SCHEMA_DEFINITION ||
        definition.kind === Kind.SCHEMA_EXTENSION,
    );

    if (typeDefs.length === 0) {
      return "";
    }

    const schemaDocument: DocumentNode = {
      kind: Kind.DOCUMENT,
      definitions: typeDefs as DefinitionNode[],
    };

    return print(schemaDocument).trim();
  }

  private static resolveRootTypes(document: DocumentNode): RootTypes {
    const rootTypes: RootTypes = {};
    const hasExplicitSchema = document.definitions.some(
      (definition) => definition.kind === Kind.SCHEMA_DEFINITION,
    );
    if (!hasExplicitSchema) {
      for (const method of OPERATION_TYPES) {
        rootTypes[method] = ROOT_TYPES[method].name;
      }
    }
    for (const definition of document.definitions) {
      if (definition.kind === Kind.SCHEMA_DEFINITION || definition.kind === Kind.SCHEMA_EXTENSION) {
        for (const root of definition.operationTypes ?? []) {
          rootTypes[root.operation] = root.type.name.value;
        }
      }
    }
    return rootTypes;
  }

  private static collectOperations(
    document: DocumentNode,
    rootTypes: RootTypes,
  ): RootFields {
    const fields: RootFields = { queries: [], mutations: [], subscriptions: [] };
    for (const definition of document.definitions) {
      if (definition.kind !== Kind.OBJECT_TYPE_DEFINITION && definition.kind !== Kind.OBJECT_TYPE_EXTENSION) {
        continue;
      }

      for (const method of OPERATION_TYPES) {
        if (definition.name.value === rootTypes[method]) {
          fields[ROOT_TYPES[method].field].push(...(definition.fields ?? []).map((field) => ({
            name: field.name.value,
            sdl: print(field).trim(),
          })));
        }
      }
    }

    return fields;
  }

  private static collectObjectTypes(
    document: DocumentNode,
    excludedNames: string[],
  ): GraphQLType[] {
    const types: GraphQLType[] = [];

    for (const definition of document.definitions) {
      if (definition.kind !== Kind.OBJECT_TYPE_DEFINITION) {
        continue;
      }

      const objectType = definition as ObjectTypeDefinitionNode;
      if (excludedNames.includes(objectType.name.value)) {
        continue;
      }

      types.push({
        name: objectType.name.value,
        sdl: print(objectType).trim(),
      });
    }

    return types;
  }

  private static collectScalars(document: DocumentNode): string[] {
    return document.definitions
      .filter((definition) => definition.kind === Kind.SCALAR_TYPE_DEFINITION)
      .map((definition) => (definition as any).name.value);
  }
}

const ROOT_TYPES = {
  query: { name: "Query", field: "queries" },
  mutation: { name: "Mutation", field: "mutations" },
  subscription: { name: "Subscription", field: "subscriptions" },
} as const;
type OperationType = keyof typeof ROOT_TYPES;
type RootTypes = Partial<Record<OperationType, string>>;
type RootFields = Required<Pick<GraphQLData, (typeof ROOT_TYPES)[OperationType]["field"]>>;
const OPERATION_TYPES = Object.keys(ROOT_TYPES) as OperationType[];

export function hasHistoricalGraphqlOperation(
  source: string,
  method: string | undefined,
  name: string,
  sdl: string,
): boolean {
  if (method !== "query" && method !== "mutation") {
    return false;
  }
  const field = readField(sdl);
  if (field?.name.value !== name) {
    return false;
  }
  const printed = print(field);
  return parse(source).definitions.some((type) =>
    (type.kind === Kind.OBJECT_TYPE_DEFINITION || type.kind === Kind.OBJECT_TYPE_EXTENSION) &&
    type.name.value.toLowerCase() === method &&
    type.fields?.some((candidate) => candidate.name.value === name && print(candidate) === printed),
  );
}

export function sameGraphqlField(left: string, right: string): boolean {
  if (left === right) {
    return true;
  }
  const saved = readField(left);
  const current = readField(right);
  return saved !== undefined && current !== undefined && print(saved) === print(current);
}

function readField(sdl: string): FieldDefinitionNode | undefined {
  try {
    const definitions = parse(`type SavedField {\n${sdl}\n}`).definitions;
    const [definition] = definitions;
    return definitions.length === 1 && definition.kind === Kind.OBJECT_TYPE_DEFINITION &&
      definition.fields?.length === 1 ? definition.fields[0] : undefined;
  } catch {
    return undefined;
  }
}
