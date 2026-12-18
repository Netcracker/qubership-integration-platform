const XML_NS = "http://www.w3.org/XML/1998/namespace";
const URI_SCHEME_PATTERN = /^[a-zA-Z][a-zA-Z\d+.-]*:/;

function decodeSegment(segment: string): string {
  try {
    return decodeURIComponent(segment);
  } catch {
    return segment;
  }
}

/**
 * Resolves a relative reference against a path relative to the API source directory.
 * A trailing slash on `basePath` indicates a directory base (for example from
 * `xml:base="types/"`). Returns `null` when the reference uses an external URI
 * scheme or traverses above the API source directory.
 */
export function resolveWorkspaceRelativePath(
  basePath: string,
  reference: string,
  preserveTrailingSlash = false,
): string | null {
  const trimmed = reference.trim();
  if (!trimmed || URI_SCHEME_PATTERN.test(trimmed)) {
    return null;
  }
  const withoutFragment = trimmed.split("#", 1)[0].split("?", 1)[0].replace(/\\/g, "/");
  if (!withoutFragment) {
    return basePath;
  }
  const trailingSlash = preserveTrailingSlash && /(?:^|\/)(?:\.|\.\.)$|\/$/.test(withoutFragment);
  const normalizedBase = basePath.replace(/\\/g, "/");
  const segments: string[] = [];
  if (!withoutFragment.startsWith("/")) {
    const baseDir = normalizedBase.endsWith("/")
      ? normalizedBase.slice(0, -1)
      : normalizedBase.includes("/")
        ? normalizedBase.slice(0, normalizedBase.lastIndexOf("/"))
        : "";
    if (baseDir) {
      for (const segment of baseDir.split("/")) {
        if (segment && segment !== ".") {
          segments.push(segment);
        }
      }
    }
  }
  for (const rawSegment of withoutFragment.split("/")) {
    if (!rawSegment || rawSegment === ".") {
      continue;
    }
    if (rawSegment === "..") {
      if (segments.length === 0) {
        return null;
      }
      segments.pop();
    } else {
      segments.push(decodeSegment(rawSegment));
    }
  }
  const joined = segments.join("/");
  if (!joined) {
    return trailingSlash ? "" : null;
  }
  return trailingSlash ? `${joined}/` : joined;
}

/**
 * Computes the effective base path of an XML element from `xml:base` attributes
 * on the element and its ancestors (W3C XML Base). Returns `null` when an
 * `xml:base` value cannot be resolved within the API source set.
 */
export function resolveElementXmlBase(
  element: Element,
  documentUri: string,
): string | null {
  const bases: string[] = [];
  let current: Node | null = element;
  while (current && current.nodeType === 1) {
    const el = current as Element;
    const xmlBase = el.getAttributeNS(XML_NS, "base") || el.getAttribute("xml:base");
    if (xmlBase && xmlBase.trim().length > 0) {
      bases.push(xmlBase.trim());
    }
    current = current.parentNode;
  }
  let effectiveBase = documentUri;
  for (let i = bases.length - 1; i >= 0; i--) {
    const next = resolveWorkspaceRelativePath(effectiveBase, bases[i], true);
    if (next === null) {
      return null;
    }
    effectiveBase = next;
  }
  return effectiveBase;
}
