import type { Element } from "@netcracker/qip-schemas";
import type { Uri } from "vscode";
import { extractFilename } from "./file/fileExtensions";

export class MissingChainResourceError extends Error {
  constructor(
    readonly chainUri: Uri,
    readonly filename: string,
    readonly resourceUri: Uri,
  ) {
    super(
      `Resource "${filename}" was not found for "${extractFilename(chainUri)}".`,
    );
  }
}

export class MissingElementResourceError extends Error {
  constructor(
    readonly resource: MissingChainResourceError,
    readonly element: Pick<Element, "id" | "name">,
    readonly initialContent: string,
  ) {
    super(resource.message);
  }
}
