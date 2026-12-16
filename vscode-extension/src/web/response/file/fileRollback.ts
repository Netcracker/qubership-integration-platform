import type { Uri } from "vscode";
import { fileApi, getAtomicFileWriter } from "./fileApiProvider";
import { isFileNotFound } from "./serviceFiles";

export async function readBytesIfPresent(uri: Uri): Promise<Uint8Array | undefined> {
  try {
    return await fileApi.readFileBytes(uri);
  } catch (error) {
    if (!isFileNotFound(error)) {
      throw error;
    }
  }
}

function sameBytes(first: Uint8Array, second: Uint8Array): boolean {
  return first.length === second.length && first.every((byte, index) => byte === second[index]);
}

export async function removeCreatedFile(uri: Uri, expected?: Uint8Array): Promise<void> {
  if (expected) {
    const current = await readBytesIfPresent(uri);
    if (!current || !sameBytes(current, expected)) {
      return;
    }
  }
  try {
    await fileApi.deleteFile(uri);
  } catch (error) {
    if (!isFileNotFound(error) && await readBytesIfPresent(uri)) {
      throw error;
    }
  }
}

export function recordFileReplacement(
  register: (uri: Uri, restore: () => Promise<void>) => void,
  revertEdit: () => Promise<void>,
) {
  const atomic = getAtomicFileWriter();
  const replace = atomic ?? fileApi.writeFile;
  return async (uri: Uri, updated: Uint8Array): Promise<void> => {
    const original = await fileApi.readFileBytes(uri);
    let completed = false;
    register(uri, async () => {
      const current = await readBytesIfPresent(uri);
      if (!current || sameBytes(current, original)) {
        return;
      }
      if (sameBytes(current, updated) || (!atomic && !completed)) {
        await replace(uri, original);
      } else {
        await revertEdit();
      }
    });
    await replace(uri, updated);
    completed = true;
  };
}
