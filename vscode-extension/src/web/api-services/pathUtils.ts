export function normalizePath(value: string): string {
  return value
    .replace(/\\/g, "/")
    .split("/")
    .reduce<string[]>((segments, segment) => {
      if (!segment || segment === ".") {
        return segments;
      }
      if (segment === "..") {
        segments.pop();
      } else {
        segments.push(segment);
      }
      return segments;
    }, [])
    .join("/");
}

export async function sameFileContent(first: File, second: File): Promise<boolean> {
  if (first.size !== second.size) {
    return false;
  }
  const left = new Uint8Array(await first.arrayBuffer());
  const right = new Uint8Array(await second.arrayBuffer());
  return left.every((byte, index) => byte === right[index]);
}
