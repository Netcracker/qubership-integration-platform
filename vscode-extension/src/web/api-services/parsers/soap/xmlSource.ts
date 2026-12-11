export function decodeXmlSource(bytes: Uint8Array): string {
  const [first, second] = bytes;
  if (first === 0xff && second === 0xfe || first === 0x3c && second === 0) {
    return new TextDecoder("utf-16le", { fatal: true }).decode(bytes);
  }
  if (first === 0xfe && second === 0xff || first === 0 && second === 0x3c) {
    return new TextDecoder("utf-16be", { fatal: true }).decode(bytes);
  }
  const header = new TextDecoder().decode(bytes.subarray(0, 256));
  const declaration = /^<\?xml\s[^?]*/i.exec(header)?.[0] ?? "";
  const encoding = /\bencoding\s*=\s*["']([^"']+)["']/i.exec(declaration)?.[1];
  if (encoding?.toLowerCase() === "iso-8859-1") {
    return Array.from(bytes, (byte) => String.fromCodePoint(byte)).join("");
  }
  return new TextDecoder(encoding ?? "utf-8", { fatal: true }).decode(bytes);
}
