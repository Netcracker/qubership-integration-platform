import type { Uri } from "vscode";

export type FileFilter = {
  extension: string;
  acceptFile?: (file: Uri) => boolean;
  predicate?: (fileContent: any, file?: Uri) => boolean;
  findFirst: boolean;
  skipUnreadable?: boolean;
  onUnreadable?: (uri: Uri, error: unknown) => void;
};
