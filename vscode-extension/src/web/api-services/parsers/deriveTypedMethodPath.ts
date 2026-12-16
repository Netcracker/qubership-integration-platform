import type { APIOperation, WSDLOperation } from "@netcracker/qip-schemas";

type ReadableOperation =
  | APIOperation
  | {
      id: string;
      type: "wsdl";
      protocol?: WSDLOperation["protocol"] | null;
      binding?: string | null;
      method?: string;
      path?: string;
    };

const TYPED_OPERATION_KINDS: ReadonlySet<string> = new Set([
  "openapi",
  "asyncapi",
  "protobuf",
  "graphql",
  "wsdl",
] satisfies APIOperation["type"][]);

export function deriveMethodPath(typed: ReadableOperation): { method: string; path: string | null } {
  switch (typed.type) {
    case "openapi":
      return { method: (typed.method ?? "").toUpperCase(), path: typed.path };
    case "asyncapi":
      return { method: typed.method, path: typed.channel };
    case "protobuf": {
      const pkg = typeof typed.javaPackage === "string" ? typed.javaPackage : typed.package;
      return { method: typed.rpcMethod, path: pkg ? `${pkg}.${typed.service}` : typed.service };
    }
    case "graphql": {
      let path: string | null = null;
      if (typeof typed.sdl === "string") {
        path = typed.sdl;
      } else if (typeof typed.path === "string") {
        path = typed.path;
      }
      return {
        method: typed.operationType,
        path,
      };
    }
    case "wsdl":
      return { method: typeof typed.method === "string" ? typed.method : "POST",
        path: typeof typed.path === "string" ? typed.path : "" };
  }
}

// Legacy `.specification` operations carry their own method and path without a type discriminator.
export function isTypedOperation(value: unknown): value is ReadableOperation {
  return (
    typeof value === "object" &&
    value !== null &&
    typeof (value as { type?: unknown }).type === "string" &&
    TYPED_OPERATION_KINDS.has((value as { type: string }).type)
  );
}
