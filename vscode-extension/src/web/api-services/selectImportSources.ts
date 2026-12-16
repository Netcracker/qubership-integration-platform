import { SpecificationTypeDetector, type SourceProtocol } from "../services/SpecificationTypeDetector";
import { ApiSpecificationType } from "./importApiTypes";
import { GraphQLSpecificationParser, ProtoSpecificationParser, SoapSpecificationParser } from "./parsers";
import { createOpenApiSourceCache } from "./parsers/openApiSourceDocuments";
import { openApiSourceGroups } from "./parsers/openApiReferences";
import { normalizePath } from "./pathUtils";

type ProtoSources = Map<File, ReturnType<typeof ProtoSpecificationParser.describeSource>>;

function versionFromName(file: File): string | undefined {
  const filename = normalizePath(file.name).split("/").pop() ?? "";
  return /(?:^|\D)(\d+\.\d+\.\d+)/.exec(filename)?.[1];
}

export interface ImportOptions {
  metadataOnly?: boolean;
  archiveUpload?: boolean;
  documents?: Map<File, any>;
  nextAutomaticVersion?: () => string;
  asyncProtocol?: string;
  classifications?: ReadonlyMap<File, SourceProtocol | null>;
}

export async function selectImportSources(
  files: File[],
  cache: Map<string, Promise<string>>,
  documents: Map<File, any>,
  options?: ImportOptions,
) {
  const archiveUpload = options?.archiveUpload ?? false;
  const initialProtoFiles = files.filter(isProtoFile);
  const protoMetadata: ProtoSources = new Map();
  if (initialProtoFiles.length > 1 || archiveUpload) {
    for (const file of initialProtoFiles) {
      const text = await SpecificationTypeDetector.readSource(file, cache);
      protoMetadata.set(file, ProtoSpecificationParser.describeSource(text, normalizePath(file.name)));
    }
  }
  if (archiveUpload && initialProtoFiles.length) {
    const renamed = normalizeProtoArchiveFiles(protoMetadata, cache);
    files = files.map((file) => renamed.get(file) ?? file);
  }
  const protoImports = protoMetadata.size > 1 ? groupProtoSources(protoMetadata, archiveUpload) : undefined;
  const classified = await Promise.all(
    files.map(async (file) => ({
      file,
      type: (options?.classifications?.has(file)
        ? options.classifications.get(file)
        : await SpecificationTypeDetector.detectSource(file, cache, options?.asyncProtocol, documents).catch(
            () => null,
          )
      )?.format,
    })),
  );
  const wsdlFiles = classified
    .filter(({ type }) => type === ApiSpecificationType.SOAP)
    .map(({ file }) => file);
  const wsdlDependencies =
    !archiveUpload && wsdlFiles.length > 1
      ? SoapSpecificationParser.importedWsdlPaths(
          await Promise.all(
            wsdlFiles.map(async (file) => ({
              uri: normalizePath(file.name),
              content: (await readContent(file, cache)) ?? "",
            })),
          ),
        )
      : undefined;
  const candidates = classified.filter(
    ({ file }) =>
      !wsdlDependencies?.has(normalizePath(file.name)) &&
      (!protoImports || !isProtoFile(file) || protoImports.has(file)),
  );
  const openApiFiles = candidates
    .filter(({ type }) => type === ApiSpecificationType.HTTP)
    .map(({ file }) => file);
  const openApiDocuments =
    openApiFiles.length > 0
      ? await Promise.all(
          files.map(async (file) => ({
            path: normalizePath(file.name),
            text: (await readContent(file, cache)) ?? "",
            parsed: documents.get(file),
          })),
        )
      : undefined;
  const openApiCache = openApiDocuments ? createOpenApiSourceCache(openApiDocuments) : undefined;
  const openApiRoots =
    openApiFiles.length > 1 && openApiDocuments
      ? openApiSourceGroups(
          openApiDocuments,
          openApiFiles.map((file) => normalizePath(file.name)),
          openApiCache,
          archiveUpload ? "archive" : "loose",
        )
      : undefined;
  let graphqlArchive: ReturnType<typeof GraphQLSpecificationParser.prepareArchive> | undefined;
  let roots = candidates;
  if (archiveUpload) {
    roots = candidates.filter(
      ({ file, type }) => type && (!openApiRoots || openApiRoots.has(normalizePath(file.name))),
    );
    if (roots.length > 1 && roots.every(({ type }) => type === ApiSpecificationType.GRAPHQL)) {
      const documents = await Promise.all(
        roots.map(async ({ file }) => ({
          path: normalizePath(file.name),
          content: await SpecificationTypeDetector.readSource(file, cache),
        })),
      );
      graphqlArchive = GraphQLSpecificationParser.prepareArchive(documents);
      const rootPath = graphqlArchive.path;
      roots = roots.filter(({ file }) => normalizePath(file.name) === rootPath);
    } else if (roots.length > 1 && roots.every(({ type }) => type === ApiSpecificationType.SOAP)) {
      const documents = await Promise.all(
        wsdlFiles.map(async (file) => ({
          uri: file.name,
          content: await SpecificationTypeDetector.readSource(file, cache),
        })),
      );
      const root = SoapSpecificationParser.archiveRoot(
        documents,
        wsdlFiles.map((file) => file.name),
      );
      roots = roots.filter(({ file }) => file.name === root);
    } else if (roots.length > 1) {
      const names = roots.map(({ file }) => file.name).join(", ");
      throw new Error(
        `The ZIP archive contains more than one API definition: ${names}. Upload each definition and its dependencies in a separate ZIP archive.`,
      );
    }
  }
  const selectedRoots: Array<{
    file: File;
    specificationType: ApiSpecificationType;
    sources: File[];
    explicitVersion?: string;
  }> = [];
  for (const { file, type: specificationType } of roots) {
    if (!specificationType) {
      const extension = SpecificationTypeDetector.fileExtension(file.name);
      if (
        extension === ".xsd" ||
        (openApiFiles.length > 0 && [".yaml", ".yml", ".json"].includes(extension))
      ) {
        continue;
      }
      throw new Error(`Unsupported specification format: ${file.name}`);
    }
    if (
      specificationType === ApiSpecificationType.HTTP &&
      openApiRoots &&
      !openApiRoots.has(normalizePath(file.name))
    ) {
      continue;
    }
    let sources: File[];
    if (archiveUpload) {
      sources = files;
    } else if (specificationType === ApiSpecificationType.HTTP && openApiRoots && openApiRoots.size > 1) {
      const required = openApiRoots.get(normalizePath(file.name))!;
      sources = files.filter((source) => required.has(normalizePath(source.name)));
    } else if (specificationType === ApiSpecificationType.GRAPHQL) {
      sources = [file];
    } else {
      sources = protoImports?.get(file) ?? files;
    }
    if (graphqlArchive) {
      documents.set(file, graphqlArchive.data);
    }
    const explicitVersion = await extractExplicitVersionFromFile(file, cache, documents.get(file));
    selectedRoots.push({ file, specificationType, sources, explicitVersion });
  }
  return { selectedRoots, openApiCache };
}

export function isProtoFile(file: File): boolean {
  return (
    SpecificationTypeDetector.detectByExtension(SpecificationTypeDetector.fileExtension(file.name)) ===
    ApiSpecificationType.GRPC
  );
}

function normalizeProtoArchiveFiles(
  metadata: ProtoSources,
  cache: Map<string, Promise<string>>,
): Map<File, File> {
  const renamed = new Map<File, File>();
  // A stripped path can be another entry's original path.
  const entries = Array.from(metadata, ([file, { imports }]) => {
    const path = normalizePath(file.name);
    return { file, path, imports, content: cache.get(path)! };
  });

  const allImportsResolveFromRoot = (paths: Set<string>) =>
    entries.every(({ imports }) =>
      imports.every(
        (imported) =>
          paths.has(normalizePath(imported)) || ProtoSpecificationParser.isBuiltinImport(imported),
      ),
    );

  const currentPaths = new Set(entries.map(({ path }) => path));
  if (allImportsResolveFromRoot(currentPaths)) {
    return renamed;
  }

  const splitPaths = entries.map(({ path }) => path.split("/"));
  const minSegments = Math.min(...splitPaths.map((segments) => segments.length));
  let commonPrefixLength = 0;
  while (commonPrefixLength < minSegments - 1) {
    const segment = splitPaths[0][commonPrefixLength];
    if (!splitPaths.every((segments) => segments[commonPrefixLength] === segment)) {
      break;
    }
    commonPrefixLength++;
    const strippedPaths = new Set(splitPaths.map((segments) => segments.slice(commonPrefixLength).join("/")));
    if (allImportsResolveFromRoot(strippedPaths)) {
      const prefix = splitPaths[0].slice(0, commonPrefixLength).join("/") + "/";
      for (const { file, path, content } of entries) {
        const name = path.slice(prefix.length);
        const normalized = new File([file], name, { type: file.type });
        renamed.set(file, normalized);
        metadata.set(normalized, metadata.get(file)!);
        metadata.delete(file);
        cache.set(name, content);
      }
      break;
    }
  }
  return renamed;
}

function groupProtoSources(metadata: ProtoSources, archiveUpload: boolean): Map<File, File[]> {
  const files = [...metadata.keys()];
  const filesByPath = new Map(files.map((file) => [normalizePath(file.name), file]));
  const dependencies = new Map<File, File[]>();
  const rpcFiles: File[] = [];
  for (const file of files) {
    const { imports, hasRpc } = metadata.get(file)!;
    if (hasRpc) {
      rpcFiles.push(file);
    }
    dependencies.set(
      file,
      imports.flatMap((name) => {
        const target = filesByPath.get(normalizePath(name));
        return target ? [target] : [];
      }),
    );
  }
  if (!rpcFiles.length) {
    const names = files.map((file) => file.name).join(", ");
    throw new Error(
      `Proto specification (${names}) declares no RPC method. Add a service with at least one rpc method and retry.`,
    );
  }

  const imported = new Set<File>();
  const sourcesByRoot = new Map<File, Set<File>>();
  for (const root of rpcFiles) {
    const sources = new Set([root]);
    for (const source of sources) {
      dependencies.get(source)?.forEach((dependency) => sources.add(dependency));
      if (source !== root) {
        imported.add(source);
      }
    }
    sourcesByRoot.set(root, sources);
  }
  const independentRoots = rpcFiles.filter((file) => !imported.has(file));
  const roots = independentRoots.length ? independentRoots : rpcFiles;
  if (archiveUpload) {
    const primary = roots.reduce(
      (first, file) => (normalizePath(file.name) < normalizePath(first.name) ? file : first),
      roots[0],
    );
    return new Map([[primary, files]]);
  }
  const explicitVersions = new Map<string, [File, ...File[]]>();
  const unversionedRoots: File[] = [];
  for (const root of roots) {
    const version = versionFromName(root);
    if (version === undefined) {
      unversionedRoots.push(root);
      continue;
    }
    const entry = explicitVersions.get(version);
    if (entry) {
      entry.push(root);
    } else {
      explicitVersions.set(version, [root]);
    }
  }

  const importsByRoot = new Map<File, File[]>();
  for (const versionRoots of explicitVersions.values()) {
    const primary = versionRoots.reduce(
      (first, file) => (normalizePath(file.name) < normalizePath(first.name) ? file : first),
      versionRoots[0],
    );
    const sources = files.filter((file) => versionRoots.some((root) => sourcesByRoot.get(root)?.has(file)));
    importsByRoot.set(primary, sources);
  }
  for (const root of unversionedRoots) {
    const sources = files.filter((file) => sourcesByRoot.get(root)?.has(file));
    importsByRoot.set(root, sources);
  }
  return importsByRoot;
}

async function extractExplicitVersionFromFile(
  file: File,
  contentCache?: Map<string, Promise<string>>,
  parsed?: any,
): Promise<string | undefined> {
  const content = parsed ? await readContent(file, contentCache) : undefined;
  const declaredVersion = SpecificationTypeDetector.extractSpecVersion(parsed, "", content);
  if (declaredVersion) {
    return declaredVersion;
  }
  return versionFromName(file);
}

export async function readContent(file: File, cache?: Map<string, Promise<string>>): Promise<string | null> {
  try {
    return await SpecificationTypeDetector.readSource(file, cache);
  } catch {
    return null;
  }
}
