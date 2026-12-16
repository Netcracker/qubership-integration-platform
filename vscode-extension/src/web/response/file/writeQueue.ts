import { Uri } from "vscode";

export function createWriteQueue() {
  const pendingWrites = new Map<string, Promise<void>>();

  return async <T>(uri: Uri, apply: () => Promise<T>): Promise<T> => {
    const key = uri.toString();
    const previous = pendingWrites.get(key) ?? Promise.resolve();
    const write = previous.then(apply);
    const completion = write.then(
      () => undefined,
      () => undefined,
    );
    pendingWrites.set(key, completion);
    try {
      return await write;
    } finally {
      if (pendingWrites.get(key) === completion) {
        pendingWrites.delete(key);
      }
    }
  };
}

export const queueYamlWrite = createWriteQueue();
const queueServiceChange = createWriteQueue();

export function withServiceChange<T>(file: Uri, apply: () => Promise<T>): Promise<T> {
  return queueServiceChange(Uri.joinPath(file, ".."), apply);
}
