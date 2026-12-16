import * as protobuf from "protobufjs";
import { normalizePath } from "../pathUtils";
import {
  ProtoOperationResolver,
  buildProtoOperationSpecification,
} from "./proto/ProtoOperationResolver";
import { ProtoTypeDefinitionBuilder } from "./proto/ProtoTypeDefinitionBuilder";
import type { ProtoData, ProtoMethod, ProtoService } from "./proto/ProtoTypes";

const additionalProtoBuiltins = new Map<string, protobuf.INamespace>([
  ["google/protobuf/api.proto", require("protobufjs/google/protobuf/api.json")],
  ["google/protobuf/descriptor.proto", require("protobufjs/google/protobuf/descriptor.json")],
  ["google/protobuf/source_context.proto", require("protobufjs/google/protobuf/source_context.json")],
  ["google/protobuf/type.proto", require("protobufjs/google/protobuf/type.json")],
]);

const protoBuiltinImports = new Map<string, string[]>([
  ["google/protobuf/api.proto", ["google/protobuf/source_context.proto", "google/protobuf/type.proto"]],
  ["google/protobuf/type.proto", ["google/protobuf/any.proto", "google/protobuf/source_context.proto"]],
]);

type ProtoFilePackage = Required<Pick<ProtoService, "packageName" | "javaPackage">>;

export function protoRpcName(packageName: string, service: string, method: string): string {
  return [packageName, service, method].join(".");
}

export class ProtoSpecificationParser {
  static isBuiltinImport(filename: string): boolean {
    const normalized = normalizePath(filename);
    return (
      additionalProtoBuiltins.has(normalized) ||
      Boolean(protobuf.common.get(normalized))
    );
  }

  static describeSource(
    content: string,
    filename?: string,
  ): { imports: string[]; hasRpc: boolean } {
    try {
      const parsed = protobuf.parse(content, { keepCase: true });
      return {
        imports: [...(parsed.imports ?? []), ...(parsed.weakImports ?? [])],
        hasRpc: this.collectServices(parsed.root).some((service) => service.methodsArray.length > 0),
      };
    } catch (error) {
      throw this.formatParseError(error, filename);
    }
  }

  private static formatParseError(error: unknown, filename?: string): Error {
    const message = error instanceof Error ? error.message : String(error);
    if (!filename || message.includes(filename)) {
      return error instanceof Error ? error : new Error(message);
    }
    return new Error(`Invalid Protobuf in "${filename}": ${message}`);
  }

  static async parseProtoContent(
    content: string,
    path = "source.proto",
    additionalDocuments: Array<{ path: string; text: string }> = [],
    options?: { requireRootRelativeImports?: boolean; requireImports?: boolean },
  ): Promise<ProtoData> {
    return this.parseProtoDocuments(
      content,
      path,
      additionalDocuments,
      options?.requireRootRelativeImports ?? false,
      options?.requireImports ?? false,
    );
  }

  private static parseProtoDocuments(
    content: string,
    path: string,
    additionalDocuments: Array<{ path: string; text: string }>,
    requireRootRelativeImports: boolean,
    requireImports: boolean,
  ): ProtoData {
    const root = new protobuf.Root();
    const documents = new Map(
      [{ path, text: content }, ...additionalDocuments].map(({ path, text }) => [
        normalizePath(path),
        text,
      ]),
    );
    const symbolSources = new Map<protobuf.ReflectionObject, string>();
    const loadedBuiltins = new Set<string>();
    const standardTypes = new Set<protobuf.Type>();
    const loadBuiltin = (filename: string): boolean => {
      if (loadedBuiltins.has(filename) || documents.has(filename)) {
        return true;
      }
      const definition = additionalProtoBuiltins.get(filename) ?? protobuf.common.get(filename);
      const google = definition?.nested?.google as protobuf.INamespace | undefined;
      const standard = google?.nested?.protobuf as protobuf.INamespace | undefined;
      const entries = standard?.nested;
      if (!entries) {
        return false;
      }
      loadedBuiltins.add(filename);
      protoBuiltinImports.get(filename)?.forEach(loadBuiltin);
      const namespace = root.define("google.protobuf");
      const additions = Object.entries(entries).filter(([name]) => !namespace.get(name));
      namespace.addJSON(Object.fromEntries(additions));
      for (const [name] of additions) {
        const type = namespace.get(name);
        if (type) {
          symbolSources.set(type, filename);
        }
        if (type instanceof protobuf.Type) {
          standardTypes.add(type);
          this.collectTypes(type, standardTypes);
        }
      }
      return true;
    };
    const serviceOwners = new Map<protobuf.Service, ProtoFilePackage>();
    const declarationSources = new Map<protobuf.Method | protobuf.Field, string>();
    let primary: { path: string; owner: ProtoFilePackage } | undefined;

    for (const [filename, text] of documents) {
      const fileRoot = new protobuf.Root();
      const { parsed, owner } = this.parseFile(text, fileRoot, filename);
      const basename = filename.slice(filename.lastIndexOf("/") + 1);
      const fileTypes = new Set<protobuf.Type>();
      this.collectTypes(fileRoot, fileTypes);
      const standard = owner.packageName === "google.protobuf" && this.isBuiltinImport(`google/protobuf/${basename}`);
      for (const type of fileTypes) {
        if (standard) {
          standardTypes.add(type);
        }
        type.fieldsArray.forEach((field) => declarationSources.set(field, filename));
      }
      const directory = filename.slice(0, filename.lastIndexOf("/") + 1);
      const imports = [...(parsed.imports ?? []), ...(parsed.weakImports ?? [])];
      for (const imported of imports) {
        const normalizedImport = normalizePath(imported);
        if (
          documents.has(normalizedImport) ||
          (!requireRootRelativeImports && documents.has(normalizePath(directory + imported)))
        ) {
          continue;
        }
        if (!loadBuiltin(normalizedImport) && requireImports && parsed.imports?.includes(imported)) {
          throw new Error(`Missing Protobuf source "${imported}" imported by "${filename}"`);
        }
      }
      const fileServices = this.collectServices(fileRoot);
      this.mergeNamespace(root, fileRoot, filename, symbolSources);
      for (const service of fileServices) {
        serviceOwners.set(service, owner);
        service.methodsArray.forEach((method) => declarationSources.set(method, filename));
        if (service.methodsArray.length > 0 && (!primary || filename < primary.path)) {
          primary = { path: filename, owner };
        }
      }
    }

    if (serviceOwners.size === 0) {
      throw new Error(
        "Proto specification must declare at least one service definition",
      );
    }
    if (!primary) {
      throw new Error(
        "Proto specification must declare at least one RPC method",
      );
    }

    this.resolveDeclarations(root, declarationSources);
    const services = Array.from(serviceOwners, ([service, owner]) =>
      this.convertService(service, owner),
    );
    const { packageName, javaPackage } = primary.owner;

    return {
      type: "PROTO",
      packageName,
      package: packageName,
      javaPackage,
      rootPath: primary.path,
      services,
      typeDefinitions: ProtoTypeDefinitionBuilder.build(root, standardTypes),
    };
  }

  private static resolveDeclarations(
    root: protobuf.Root,
    sources: ReadonlyMap<protobuf.Method | protobuf.Field, string>,
  ): void {
    try {
      root.resolveAll();
    } catch (rootError) {
      for (const [declaration, source] of sources) {
        try {
          declaration.resolve();
        } catch (error) {
          const kind = declaration instanceof protobuf.Method ? "RPC" : "field";
          const detail = error instanceof Error ? error.message : String(error);
          throw new Error(
            `Cannot resolve Protobuf types for ${kind} "${normalizeFullName(declaration.fullName)}" in "${source}". ${detail}. Correct the type name or add the source that defines it.`,
          );
        }
      }
      throw rootError;
    }
  }

  private static collectTypes(namespace: protobuf.NamespaceBase, types: Set<protobuf.Type>): void {
    for (const child of namespace.nestedArray) {
      if (child instanceof protobuf.Type) {
        types.add(child);
      }
      if (child instanceof protobuf.Namespace) {
        this.collectTypes(child, types);
      }
    }
  }

  static readRpcPaths(sources: string[]): Map<string, string> {
    const paths = new Map<string, string>();
    for (const source of sources) {
      const root = new protobuf.Root();
      const { owner } = this.parseFile(source, root);
      for (const service of this.collectServices(root)) {
        const path = [owner.javaPackage, service.name].filter(Boolean).join(".");
        for (const method of service.methodsArray) {
          paths.set(protoRpcName(owner.packageName, service.name, method.name), path);
        }
      }
    }
    return paths;
  }

  private static parseFile(
    text: string,
    root: protobuf.Root,
    filename?: string,
  ): { parsed: protobuf.IParserResult; owner: ProtoFilePackage } {
    let parsed: protobuf.IParserResult;
    try {
      parsed = protobuf.parse(normalizeJavaPackageEscapes(text), root, {
        keepCase: true,
        alternateCommentMode: true,
      });
    } catch (error) {
      throw this.formatParseError(error, filename);
    }
    const packageName = parsed.package ?? "";
    return { parsed, owner: { packageName, javaPackage: this.readJavaPackage(root, packageName) } };
  }

  static createOperationsFromProto(
    protoData: ProtoData,
    specificationId: string,
    selectedMethod?: string,
  ): any[] {
    const resolver = new ProtoOperationResolver(protoData);
    const resolvedOperations = resolver.resolve(selectedMethod);
    const usedIds = new Set<string>();

    return resolvedOperations.map((operation) => {
      const preferredId = `${specificationId}-${operation.operationId}`;
      let id = preferredId;
      let suffix = 1;
      while (usedIds.has(id)) {
        id = `${preferredId}-${suffix}`;
        suffix++;
      }
      usedIds.add(id);
      const requestSchema = cloneSchema(operation.requestSchema);
      const responseSchema = cloneSchema(operation.responseSchema);

      return {
        id,
        name: operation.operationId,
        method: operation.rpcName,
        path: operation.path,
        // Stored separately in V103 API documents; deriveTypedMethodPath joins javaPackage and service on read.
        package: operation.packageName,
        service: operation.serviceName,
        rpcMethod: operation.rpcName,
        javaPackage: operation.javaPackage,
        specification: buildProtoOperationSpecification(
          operation,
          requestSchema,
          responseSchema,
        ),
        requestSchema: {
          "application/json": requestSchema,
        },
        responseSchemas: {
          "200": {
            "application/json": responseSchema,
          },
        },
      };
    });
  }

  private static mergeNamespace(
    target: protobuf.NamespaceBase,
    source: protobuf.NamespaceBase,
    filename: string,
    sources: Map<protobuf.ReflectionObject, string>,
  ): void {
    if (!source.nested) {
      return;
    }
    for (const child of Object.values(source.nested)) {
      const existing = target.get(child.name);
      if (
        existing instanceof protobuf.Namespace &&
        !(existing instanceof protobuf.Type) &&
        !(existing instanceof protobuf.Service) &&
        child instanceof protobuf.Namespace &&
        !(child instanceof protobuf.Type) &&
        !(child instanceof protobuf.Service)
      ) {
        if (child.options) {
          existing.setOptions(child.options, true);
        }
        this.mergeNamespace(existing, child, filename, sources);
      } else {
        child.parent = null;
        try {
          target.add(child);
        } catch (error) {
          const previous = existing && sources.get(existing);
          if (!previous) {
            throw error;
          }
          const kind = child instanceof protobuf.Service ? "service"
            : child instanceof protobuf.Type ? "message"
              : child instanceof protobuf.Enum ? "enum" : "declaration";
          const name = normalizeFullName(`${target.fullName}.${child.name}`);
          throw Object.assign(new Error(
            `Protobuf ${kind} "${name}" is declared in "${previous}" and "${filename}". Keep one declaration or give them distinct names.`,
          ), { cause: error });
        }
        sources.set(child, filename);
        if (child instanceof protobuf.Namespace && !(child instanceof protobuf.Type) && !(child instanceof protobuf.Service)) {
          this.recordSymbolSources(child, filename, sources);
        }
      }
    }
  }

  private static recordSymbolSources(
    namespace: protobuf.Namespace,
    filename: string,
    sources: Map<protobuf.ReflectionObject, string>,
  ): void {
    for (const child of namespace.nestedArray) {
      sources.set(child, filename);
      if (child instanceof protobuf.Namespace && !(child instanceof protobuf.Type) && !(child instanceof protobuf.Service)) {
        this.recordSymbolSources(child, filename, sources);
      }
    }
  }

  private static collectServices(root: protobuf.Root): protobuf.Service[] {
    const services: protobuf.Service[] = [];
    const queue: protobuf.NamespaceBase[] = [root];

    while (queue.length > 0) {
      const namespace = queue.shift()!;
      const nested = namespace.nestedArray ?? [];

      for (const element of nested) {
        if (element instanceof protobuf.Service) {
          services.push(element);
        } else if (
          element instanceof protobuf.Namespace ||
          element instanceof protobuf.Type
        ) {
          queue.push(element);
        }
      }
    }

    return services;
  }

  private static convertService(
    service: protobuf.Service,
    owner: ProtoFilePackage,
  ): ProtoService {
    const qualifiedName = normalizeFullName(service.fullName);
    const methods = service.methodsArray.map((method) =>
      this.convertMethod(service, method),
    );

    return {
      name: service.name,
      qualifiedName,
      ...owner,
      methods,
    };
  }

  private static convertMethod(
    service: protobuf.Service,
    method: protobuf.Method,
  ): ProtoMethod {
    const operationId = `${service.name}.${method.name}`;
    return {
      name: method.name,
      operationId,
      comment: method.comment ?? undefined,
      requestType: normalizeFullName(method.resolvedRequestType!.fullName),
      responseType: normalizeFullName(method.resolvedResponseType!.fullName),
      requestStream: Boolean(method.requestStream),
      responseStream: Boolean(method.responseStream),
    };
  }

  private static readJavaPackage(root: protobuf.Root, packageName: string): string {
    const namespace = packageName ? root.lookup(`.${packageName}`) : null;
    const javaPackage = namespace?.getOption("java_package") ?? root.getOption("java_package");
    // The next file can share this namespace and declare its own Java package.
    if (namespace?.options) {
      delete namespace.options.java_package;
    }
    if (root.options) {
      delete root.options.java_package;
    }
    return typeof javaPackage === "string" ? javaPackage : packageName;
  }
}

function normalizeFullName(fullName: string): string {
  return fullName.startsWith(".") ? fullName.substring(1) : fullName;
}

function cloneSchema<T>(schema: T): T {
  return JSON.parse(JSON.stringify(schema));
}

function normalizeJavaPackageEscapes(source: string): string {
  if (!/\\[0-7xX]/.test(source)) {
    return source;
  }

  const prefix = ["option", "java_package", "="];
  const tokens = /\/\/[^\r\n]*|\/\*[\s\S]*?\*\/|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[\w.]+|\S/g;
  let matched = 0;
  return source.replace(tokens, (token) => {
    if (token.startsWith("//") || token.startsWith("/*")) {
      return token;
    }
    if (matched === prefix.length && (token.startsWith('"') || token.startsWith("'"))) {
      return token.replace(/(?:\\(?:[0-7]{1,3}|[xX][\da-fA-F]{1,2}))+|\\./g, (escapes) => {
        const bytes = [...escapes.matchAll(/\\([0-7]{1,3}|[xX][\da-fA-F]{1,2})/g)]
          .map(([, digits]) => /^[xX]/.test(digits)
            ? Number.parseInt(digits.slice(1), 16)
            : Number.parseInt(digits, 8));
        if (bytes.length === 0) {
          return escapes;
        }
        const decoded = new TextDecoder().decode(Uint8Array.from(bytes));
        return /['"\\\r\n]/.test(decoded) ? escapes : decoded;
      });
    }
    if (token === prefix[matched]) {
      matched += 1;
    } else if (token === prefix[0]) {
      matched = 1;
    } else {
      matched = 0;
    }
    return token;
  });
}
