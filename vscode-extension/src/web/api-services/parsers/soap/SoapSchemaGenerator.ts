import type {
  WsdlMessage,
  WsdlMessagePart,
  WsdlOperationDetails,
  WsdlParseResult,
  WsdlQualifiedName,
  WsdlSchemaEntry,
} from "./WsdlTypes";
import { resolveElementXmlBase, resolveWorkspaceRelativePath } from "./xmlBase";

interface SoapOperationSchemas {
  request?: Record<string, any>;
  response?: Record<string, any>;
}

interface SchemaBuildContext {
  definitions: Record<string, any>;
  definitionRefs: Map<string, string>;
  namespace?: string;
  visitedGroups?: Set<string>;
}

interface SequenceElementSchema {
  propertyName: string;
  schema: any;
  required: boolean;
}

const XML_SCHEMA_NS = "http://www.w3.org/2001/XMLSchema";

export class SoapSchemaGenerator {
  private readonly schemaStore: XmlSchemaStore;

  constructor(private readonly wsdlData: WsdlParseResult) {
    this.schemaStore = new XmlSchemaStore(wsdlData.schemas);
  }

  buildOperationSchemas(): Map<string, SoapOperationSchemas> {
    const result = new Map<string, SoapOperationSchemas>();
    Object.entries(this.wsdlData.operationDetails).forEach(
      ([operationName, details]) => {
        const schemas = this.buildSchemas(details);
        if (schemas) {
          result.set(operationName, schemas);
        }
      },
    );
    return result;
  }

  buildSchemas(details?: WsdlOperationDetails): SoapOperationSchemas | undefined {
    const request = this.buildMessageContent(details?.input, details?.inputParts);
    const response = this.buildMessageContent(details?.output, details?.outputParts);
    if (!request && !response) {
      return undefined;
    }
    return {
      ...(request && { request: { "application/xml": request } }),
      ...(response && { response: { "200": { "application/xml": response } } }),
    };
  }

  private buildMessageContent(
    messageRef?: WsdlQualifiedName,
    bodyParts?: string[],
  ): Record<string, any> | undefined {
    const message = this.wsdlData.version === "2.0" && messageRef
      ? { parts: [{ element: messageRef }] as WsdlMessagePart[] }
      : this.resolveMessage(messageRef);
    if (!message || message.parts.length === 0) {
      return undefined;
    }

    const context = this.createSchemaContext();
    const properties: Record<string, any> = {};
    const required: Set<string> = new Set<string>();

    const parts = bodyParts?.map((name) => message.parts.find((part) => part.name === name)) ?? message.parts;
    parts.forEach((part, index) => {
      if (!part) {
        return;
      }
      const partSchema = this.buildSchemaForMessagePart(part, context);
      if (!partSchema) {
        return;
      }
      const propertyName =
        partSchema.propertyName ||
        part.name ||
        part.element?.name ||
        `part${index + 1}`;
      properties[propertyName] = partSchema.schema;
      if (partSchema.required) {
        required.add(propertyName);
      }
    });

    if (Object.keys(properties).length === 0) {
      return undefined;
    }

    const schema: Record<string, any> = {
      type: "object",
      properties,
    };
    if (required.size > 0) {
      schema.required = Array.from(required);
    }
    if (Object.keys(context.definitions).length > 0) {
      schema.definitions = context.definitions;
    }
    return schema;
  }

  private resolveMessage(
    messageRef?: WsdlQualifiedName,
  ): WsdlMessage | undefined {
    if (!messageRef) {
      return undefined;
    }
    const key = SoapSchemaGenerator.buildQualifiedNameKey(messageRef);
    if (this.wsdlData.messages[key]) {
      return this.wsdlData.messages[key];
    }

    // Fallback to name-only lookup
    const nameOnlyKey = SoapSchemaGenerator.buildQualifiedNameKey({
      namespace: undefined,
      name: messageRef.name,
    });
    if (this.wsdlData.messages[nameOnlyKey]) {
      return this.wsdlData.messages[nameOnlyKey];
    }

    return Object.values(this.wsdlData.messages).find(
      (message) => message.name === messageRef.name,
    );
  }

  private buildSchemaForMessagePart(
    part: WsdlMessagePart,
    context: SchemaBuildContext,
  ): SequenceElementSchema | undefined {
    if (part.element) {
      const schema = this.buildSchemaFromElement(part.element, context);
      return {
        propertyName: part.element.name,
        schema,
        required: true,
      };
    }
    if (part.type) {
      const schema = this.buildSchemaForTypeReference(part.type, context);
      return {
        propertyName: part.name || part.type.name,
        schema,
        required: true,
      };
    }
    if (part.name) {
      return {
        propertyName: part.name,
        schema: { type: "string" },
        required: true,
      };
    }
    return undefined;
  }

  private buildSchemaFromElement(
    qName: WsdlQualifiedName,
    context: SchemaBuildContext,
  ): any {
    const key = this.makeElementRefKey(qName);
    const existingDef = context.definitionRefs.get(key);
    if (existingDef) {
      return { $ref: `#/definitions/${existingDef}` };
    }

    const element = this.schemaStore.getElement(qName);
    if (!element) {
      // Fallback to primitive mapping
      return this.mapPrimitiveType(qName);
    }

    const definitionName = this.generateDefinitionName(
      "Element",
      qName,
      context,
    );
    context.definitionRefs.set(key, definitionName);
    const schemaBody = this.buildElementSchemaBody(element, { ...context, namespace: qName.namespace });
    context.definitions[definitionName] = schemaBody;
    return { $ref: `#/definitions/${definitionName}` };
  }

  private buildElementSchemaBody(
    element: Element,
    context: SchemaBuildContext,
  ): any {
    const typeAttr = element.getAttribute("type");
    if (typeAttr) {
      const resolved = this.resolveQualifiedName(element, typeAttr, context.namespace);
      if (resolved) {
        return this.buildSchemaForTypeReference(resolved, context);
      }
    }

    const complexType = this.findFirstChildElement(element, "complexType");
    if (complexType) {
      return this.buildComplexTypeSchema(complexType, context);
    }

    const simpleType = this.findFirstChildElement(element, "simpleType");
    if (simpleType) {
      return this.buildSimpleTypeSchema(simpleType, context);
    }

    return { type: "string" };
  }

  private buildSchemaForTypeReference(
    qName: WsdlQualifiedName,
    context: SchemaBuildContext,
  ): any {
    if (qName.namespace === XML_SCHEMA_NS || !qName.namespace) {
      const primitive = this.mapPrimitiveType(qName);
      if (primitive) {
        return primitive;
      }
    }

    const key = this.makeTypeRefKey(qName);
    const existingDef = context.definitionRefs.get(key);
    if (existingDef) {
      return { $ref: `#/definitions/${existingDef}` };
    }

    const typeDefinition = this.schemaStore.getType(qName);
    if (!typeDefinition) {
      return { type: "string" };
    }

    const definitionName = this.generateDefinitionName("Type", qName, context);
    context.definitionRefs.set(key, definitionName);

    const scope = { ...context, namespace: qName.namespace };
    const schemaBody = typeDefinition.kind === "complex"
      ? this.buildComplexTypeSchema(typeDefinition.element, scope)
      : this.buildSimpleTypeSchema(typeDefinition.element, scope);

    context.definitions[definitionName] = schemaBody;

    return { $ref: `#/definitions/${definitionName}` };
  }

  private buildComplexTypeSchema(
    complexType: Element,
    context: SchemaBuildContext,
  ): any {
    const modelGroup = this.buildModelGroupSchema(complexType, context);
    if (modelGroup) {
      return modelGroup;
    }

    const simpleContent = this.findFirstChildElement(
      complexType,
      "simpleContent",
    );
    if (simpleContent) {
      const extension = this.findFirstChildElement(simpleContent, "extension");
      if (extension) {
        const baseAttr = extension.getAttribute("base");
        const baseType = baseAttr
          ? this.resolveQualifiedName(extension, baseAttr, context.namespace)
          : undefined;
        if (baseType) {
          return this.buildSchemaForTypeReference(baseType, context);
        }
      }
    }

    const complexContent = this.findFirstChildElement(
      complexType,
      "complexContent",
    );
    if (complexContent) {
      const extension = this.findFirstChildElement(complexContent, "extension");
      if (extension) {
        const baseAttr = extension.getAttribute("base");
        const baseType = baseAttr
          ? this.resolveQualifiedName(extension, baseAttr, context.namespace)
          : undefined;
        let baseSchema: any = baseType
          ? this.buildSchemaForTypeReference(baseType, context)
          : { type: "object" };
        // Whichever model group the extension declares, not `xsd:sequence` alone: an `xsd:all`
        // merges the same way, and an `xsd:choice` keeps its options beside the base's fields.
        const extensionSchema = this.buildModelGroupSchema(extension, context);
        if (extensionSchema) {
          baseSchema = this.composeExtensionSchema(
            this.dereferenceDefinition(baseSchema, context),
            extensionSchema,
          );
        }
        return baseSchema;
      }
    }

    return {
      type: "object",
    };
  }

  // One place decides which model group a complex type or an extension of one declares, so the two
  // call sites cannot disagree about which groups they handle.
  private buildModelGroupSchema(
    parent: Element,
    context: SchemaBuildContext,
    enclosingMin = 1,
    enclosingMax = 1,
  ): any | undefined {
    const sequence = this.findFirstChildElement(parent, "sequence");
    if (sequence) {
      return this.buildSequenceSchema(sequence, context, enclosingMin, enclosingMax);
    }

    const all = this.findFirstChildElement(parent, "all");
    if (all) {
      return this.buildSequenceSchema(all, context, enclosingMin, enclosingMax);
    }

    const choice = this.findFirstChildElement(parent, "choice");
    if (choice) {
      return this.buildChoiceSchema(choice, context, enclosingMin, enclosingMax);
    }

    const group = this.findFirstChildElement(parent, "group");
    if (group) {
      return this.buildNamedGroupSchema(group, context, enclosingMin, enclosingMax);
    }

    return undefined;
  }

  // Each option is the object that carries the one element the option declares, so the declared
  // name survives. `buildSequenceElementSchema` reads it: a `ref` resolves against the top-level
  // declarations, a local declaration is read where it stands, and `minOccurs`/`maxOccurs` apply as
  // they do inside a sequence.
  private buildChoiceSchema(
    choice: Element,
    context: SchemaBuildContext,
    enclosingMin = 1,
    enclosingMax = 1,
  ): any | undefined {
    const maximum = this.multiplyOccurrence(enclosingMax, this.occurrence(choice, "maxOccurs"));
    if (maximum === 0) {
      return undefined;
    }
    const options: any[] = [];
    let index = 0;

    this.forEachChildElement(choice, (child) => {
      if (child.namespaceURI !== XML_SCHEMA_NS) {
        return;
      }
      if (child.localName !== "element") {
        const nested = this.buildGroup(child, context, 1, 1);
        if (nested) {
          options.push(nested);
        }
        return;
      }
      index += 1;
      const option = this.buildSequenceElementSchema(child, context, index, 1, 1);
      if (!option) {
        return;
      }
      const optionSchema: any = {
        type: "object",
        properties: { [option.propertyName]: option.schema },
      };
      if (option.required) {
        optionSchema.required = [option.propertyName];
      }
      options.push(optionSchema);
    });

    if (options.length === 0) {
      return undefined;
    }

    const fields = options.flatMap((option) => this.groupProperties(option));
    const names = [...new Set(fields.map(([name]) => name))];
    if (maximum === 1) {
      for (const option of options) {
        const allowed = new Set(this.groupProperties(option).map(([name]) => name));
        this.forbidProperties(option, names.filter((name) => !allowed.has(name)));
      }
    }
    if (names.length > 0 && (this.occurrence(choice, "minOccurs") === 0 || enclosingMin === 0)) {
      const absent = {};
      this.forbidProperties(absent, names);
      options.push(absent);
    }
    return maximum > 1
      ? { type: "object", properties: Object.fromEntries(fields), anyOf: options }
      : { anyOf: options };
  }

  private forbidProperties(schema: any, names: string[]): void {
    if (names.length > 0) {
      schema.not = { anyOf: names.map((name) => ({ required: [name] })) };
    }
  }

  private groupProperties(schema: any): [string, any][] {
    return [
      ...Object.entries(schema.properties ?? {}),
      ...(schema.anyOf ?? []).flatMap((part: any) => this.groupProperties(part)),
      ...(schema.allOf ?? []).flatMap((part: any) => this.groupProperties(part)),
    ];
  }

  private buildSequenceSchema(
    sequence: Element,
    context: SchemaBuildContext,
    enclosingMin = 1,
    enclosingMax = 1,
  ): any {
    const maximum = this.multiplyOccurrence(enclosingMax, this.occurrence(sequence, "maxOccurs"));
    if (maximum === 0) {
      return undefined;
    }
    const ownMin = this.occurrence(sequence, "minOccurs");
    const childMin = ownMin === 0 ? 1 : this.multiplyOccurrence(enclosingMin, ownMin);
    const properties: Record<string, any> = {};
    const required: Set<string> = new Set<string>();
    const groups: any[] = [];
    let index = 0;

    this.forEachChildElement(sequence, (child) => {
      if (child.namespaceURI !== XML_SCHEMA_NS) {
        return;
      }
      if (child.localName !== "element") {
        const nested = this.buildGroup(child, context, childMin, maximum);
        if (nested) {
          groups.push(nested);
        }
        return;
      }
      index += 1;
      const elementSchema = this.buildSequenceElementSchema(
        child,
        context,
        index,
        childMin,
        maximum,
      );
      if (!elementSchema) {
        return;
      }
      properties[elementSchema.propertyName] = elementSchema.schema;
      if (elementSchema.required) {
        required.add(elementSchema.propertyName);
      }
    });

    const schema: any = {
      type: "object",
      properties,
    };
    if (required.size > 0) {
      schema.required = Array.from(required);
    }
    const combined = groups.reduce((merged, group) => this.composeExtensionSchema(merged, group), schema);
    return ownMin === 0
      ? this.allowAbsentGroup(combined)
      : combined;
  }

  private allowAbsentGroup(schema: any): any {
    const { type, properties, ...present } = schema;
    const names = [...new Set(this.groupProperties(schema).map(([name]) => name))];
    if (names.length === 0 || Object.keys(present).length === 0) {
      return schema;
    }
    const absent = {};
    this.forbidProperties(absent, names);
    return { type, properties, anyOf: [present, absent] };
  }

  private buildGroup(
    group: Element,
    context: SchemaBuildContext,
    enclosingMin = 1,
    enclosingMax = 1,
  ): any {
    switch (group.localName) {
      case "sequence":
      case "all":
        return this.buildSequenceSchema(group, context, enclosingMin, enclosingMax);
      case "choice":
        return this.buildChoiceSchema(group, context, enclosingMin, enclosingMax);
      case "group":
        return this.buildNamedGroupSchema(group, context, enclosingMin, enclosingMax);
    }
  }

  private buildNamedGroupSchema(
    groupRef: Element,
    context: SchemaBuildContext,
    enclosingMin = 1,
    enclosingMax = 1,
  ): any {
    const maximum = this.multiplyOccurrence(enclosingMax, this.occurrence(groupRef, "maxOccurs"));
    if (maximum === 0) {
      return undefined;
    }
    const ownMin = this.occurrence(groupRef, "minOccurs");
    const childMin = ownMin === 0 ? 1 : this.multiplyOccurrence(enclosingMin, ownMin);
    const ref = groupRef.getAttribute("ref");
    if (!ref) {
      return undefined;
    }
    const qName = this.resolveQualifiedName(groupRef, ref, context.namespace);
    if (!qName) {
      return undefined;
    }
    const key = SoapSchemaGenerator.buildQualifiedNameKey(qName);
    if (context.visitedGroups?.has(key)) {
      return undefined;
    }
    const groupEntry = this.schemaStore.getGroup(qName);
    if (!groupEntry) {
      return undefined;
    }
    const visitedGroups = new Set(context.visitedGroups);
    visitedGroups.add(key);
    const nextContext: SchemaBuildContext = {
      ...context,
      namespace: groupEntry.namespace || qName.namespace || context.namespace,
      visitedGroups,
    };
    const schema = this.buildModelGroupSchema(groupEntry.element, nextContext, childMin, maximum);
    if (!schema) {
      return undefined;
    }
    return ownMin === 0
      ? this.allowAbsentGroup(schema)
      : schema;
  }

  private buildSequenceElementSchema(
    element: Element,
    context: SchemaBuildContext,
    index: number,
    enclosingMin = 1,
    enclosingMax = 1,
  ): SequenceElementSchema | undefined {
    const minimum = this.multiplyOccurrence(enclosingMin, this.occurrence(element, "minOccurs"));
    const maximum = this.multiplyOccurrence(enclosingMax, this.occurrence(element, "maxOccurs"));
    if (maximum === 0) {
      return undefined;
    }

    const elementRef = element.getAttribute("ref");
    let propertyName = element.getAttribute("name") || undefined;
    let schema: any | undefined;

    if (elementRef) {
      const qName = this.resolveQualifiedName(element, elementRef, context.namespace);
      propertyName = propertyName || qName?.name || `field${index}`;
      if (qName) {
        schema = this.buildSchemaFromElement(qName, context);
      }
    } else {
      propertyName = propertyName || `field${index}`;
      schema = this.buildAnonymousElementSchema(element, context);
    }

    if (!schema) {
      return undefined;
    }

    if (maximum > 1) {
      schema = { type: "array", items: schema };
      if (minimum > 0) {
        schema.minItems = minimum;
      }
      if (Number.isFinite(maximum)) {
        schema.maxItems = maximum;
      }
    }

    return {
      propertyName,
      schema,
      required: minimum > 0,
    };
  }

  private occurrence(particle: Element, attribute: "minOccurs" | "maxOccurs"): number {
    const value = particle.getAttribute(attribute)?.trim();
    return value === "unbounded" ? Infinity : Number(value || "1");
  }

  private multiplyOccurrence(enclosing: number, own: number): number {
    return enclosing === 0 || own === 0 ? 0 : enclosing * own;
  }

  private buildAnonymousElementSchema(
    element: Element,
    context: SchemaBuildContext,
  ): any {
    const typeAttr = element.getAttribute("type");
    if (typeAttr) {
      const resolvedType = this.resolveQualifiedName(element, typeAttr, context.namespace);
      if (resolvedType) {
        return this.buildSchemaForTypeReference(resolvedType, context);
      }
    }
    const complexType = this.findFirstChildElement(element, "complexType");
    if (complexType) {
      return this.buildComplexTypeSchema(complexType, context);
    }
    const simpleType = this.findFirstChildElement(element, "simpleType");
    if (simpleType) {
      return this.buildSimpleTypeSchema(simpleType, context);
    }
    return { type: "string" };
  }

  private buildSimpleTypeSchema(
    simpleType: Element,
    context: SchemaBuildContext,
  ): any {
    const restriction = this.findFirstChildElement(simpleType, "restriction");
    if (restriction) {
      const baseAttr = restriction.getAttribute("base");
      const baseType = baseAttr
        ? this.resolveQualifiedName(restriction, baseAttr, context.namespace)
        : undefined;
      const schema = this.restrictionBase(baseType, context);
      const enumerationType = schema.type;

      this.forEachChildElement(restriction, (facet) => {
        if (facet.namespaceURI !== XML_SCHEMA_NS) {
          return;
        }
        const value = facet.getAttribute("value");
        if (value === null) {
          return;
        }
        switch (facet.localName) {
          case "enumeration": {
            const lexical = value.trim();
            schema.enum ??= [];
            if (enumerationType === "number" && ["INF", "-INF", "NaN"].includes(lexical)) {
              schema.enum.push(lexical);
              delete schema.type;
            } else {
              let enumValue: string | number | boolean = value;
              if (enumerationType === "integer" || enumerationType === "number") {
                enumValue = Number(lexical);
              } else if (enumerationType === "boolean") {
                enumValue = ["1", "true"].includes(lexical);
              }
              schema.enum.push(enumValue);
            }
            break;
          }
          case "pattern":
            schema.pattern = value;
            break;
          case "minLength":
            schema.minLength = Number(value);
            break;
          case "maxLength":
            schema.maxLength = Number(value);
            break;
          case "minInclusive":
            this.setNumericBound(schema, "minimum", value);
            break;
          case "maxInclusive":
            this.setNumericBound(schema, "maximum", value);
            break;
          case "minExclusive":
            this.setNumericBound(schema, "exclusiveMinimum", value);
            break;
          case "maxExclusive":
            this.setNumericBound(schema, "exclusiveMaximum", value);
            break;
          default:
            break;
        }
      });

      return schema;
    }

    const listElement = this.findFirstChildElement(simpleType, "list");
    if (listElement) {
      const itemTypeAttr = listElement.getAttribute("itemType");
      const itemType = itemTypeAttr
        ? this.resolveQualifiedName(listElement, itemTypeAttr, context.namespace)
        : undefined;
      const itemSchema = itemType
        ? this.buildSchemaForTypeReference(itemType, context)
        : { type: "string" };
      return {
        type: "array",
        items: itemSchema,
      };
    }

    return { type: "string" };
  }

  private setNumericBound(schema: Record<string, any>, key: string, value: string): void {
    const bound = Number(value);
    if (Number.isFinite(bound)) {
      schema[key] = bound;
    }
  }

  private restrictionBase(baseType: WsdlQualifiedName | undefined, context: SchemaBuildContext): any {
    if (!baseType) {
      return this.mapPrimitiveType();
    }
    const base = this.buildSchemaForTypeReference(baseType, context);
    if (!base.$ref) {
      return base;
    }
    const resolved = this.dereferenceDefinition(base, context);
    return resolved.type ? { type: resolved.type, allOf: [base] } : this.mapPrimitiveType(baseType);
  }

  // A named base type resolves to a `$ref`, and `mergeObjectSchemas` needs the fields it points at:
  // merging the reference itself dropped every inherited field. A definition still being built is
  // absent from the map, so a type that extends itself keeps the reference.
  private dereferenceDefinition(
    schema: any,
    context: SchemaBuildContext,
  ): any {
    const ref: unknown = schema.$ref;
    if (typeof ref !== "string") {
      return schema;
    }
    const name = ref.replace("#/definitions/", "");
    return context.definitions[name] ?? schema;
  }

  // The base and the extension each declare fields, constraints, or both, and the extension adds
  // to what the base declares rather than replacing it. An `xsd:choice` arrives as an `anyOf`, and
  // a base that already composes two of them arrives as an `allOf`; `mergeObjectSchemas` keeps
  // neither, so both are collected here before it runs on what is left. A single choice sits
  // beside the fields, and several keep one `anyOf` each under `allOf`, where assigning the
  // extension's options over the base's dropped every alternative the base declared.
  private composeExtensionSchema(base: any, extension: any): any {
    const constraints: any[] = [];
    const fields: any[] = [];
    for (const schema of [base, extension]) {
      const { anyOf, allOf, ...rest } = schema ?? {};
      if (Array.isArray(allOf)) {
        constraints.push(...allOf);
      }
      if (Array.isArray(anyOf)) {
        constraints.push({ anyOf });
      }
      if (Object.keys(rest).length > 0) {
        fields.push(rest);
      }
    }

    const composed: any =
      fields.length === 2
        ? this.mergeObjectSchemas(fields[0], fields[1])
        : { ...fields[0] };
    if (constraints.length === 1 && constraints[0].anyOf) {
      composed.anyOf = constraints[0].anyOf;
    } else if (constraints.length > 0) {
      composed.allOf = constraints;
    }
    return composed;
  }

  private mergeObjectSchemas(baseSchema: any, extensionSchema: any): any {
    if (
      !baseSchema ||
      baseSchema.type !== "object" ||
      !extensionSchema ||
      extensionSchema.type !== "object"
    ) {
      return extensionSchema || baseSchema;
    }
    const merged: any = {
      type: "object",
      properties: {
        ...(baseSchema.properties ?? {}),
        ...(extensionSchema.properties ?? {}),
      },
    };
    const required = new Set<string>();
    (baseSchema.required ?? []).forEach((item: string) => required.add(item));
    (extensionSchema.required ?? []).forEach((item: string) =>
      required.add(item),
    );
    if (required.size > 0) {
      merged.required = Array.from(required);
    }
    if (baseSchema.definitions || extensionSchema.definitions) {
      merged.definitions = {
        ...(baseSchema.definitions ?? {}),
        ...(extensionSchema.definitions ?? {}),
      };
    }
    return merged;
  }

  private mapPrimitiveType(qName?: WsdlQualifiedName): any {
    if (!qName) {
      return { type: "string" };
    }
    const namespace = qName.namespace ?? XML_SCHEMA_NS;
    const name = qName.name;
    if (namespace !== XML_SCHEMA_NS) {
      return { type: "string" };
    }
    switch (name) {
      case "string":
      case "normalizedString":
      case "token":
      case "language":
      case "Name":
      case "NCName":
      case "ID":
      case "IDREF":
      case "ENTITY":
      case "QName":
        return { type: "string" };
      case "boolean":
        return { type: "boolean" };
      case "decimal":
      case "float":
      case "double":
        return { type: "number" };
      case "byte":
      case "short":
      case "int":
      case "integer":
      case "long":
      case "nonNegativeInteger":
      case "positiveInteger":
      case "negativeInteger":
      case "nonPositiveInteger":
      case "unsignedByte":
      case "unsignedShort":
      case "unsignedInt":
      case "unsignedLong":
        return { type: "integer" };
      case "date":
        return { type: "string", format: "date" };
      case "dateTime":
        return { type: "string", format: "date-time" };
      case "time":
        return { type: "string", format: "time" };
      case "base64Binary":
        return { type: "string", contentEncoding: "base64" };
      case "anyURI":
        return { type: "string", format: "uri" };
      default:
        return { type: "string" };
    }
  }

  private createSchemaContext(): SchemaBuildContext {
    return {
      definitions: {},
      definitionRefs: new Map<string, string>(),
    };
  }

  private resolveQualifiedName(
    node: Element,
    value: string,
    includedNamespace?: string,
  ): WsdlQualifiedName | undefined {
    const trimmed = value?.trim();
    if (!trimmed) {
      return undefined;
    }
    const parts = trimmed.split(":");
    let namespace: string | null;
    let localName: string;
    if (parts.length > 1) {
      const prefix = parts[0];
      localName = parts[1];
      namespace = node.lookupNamespaceURI(prefix);
    } else {
      localName = parts[0];
      namespace = node.lookupNamespaceURI(null);
    }
    if (!localName) {
      return undefined;
    }
    if (!namespace) {
      namespace = this.getSchemaTargetNamespace(node) || includedNamespace || null;
    }
    return {
      namespace: namespace || undefined,
      name: localName,
      raw: trimmed,
    };
  }

  private getSchemaTargetNamespace(node: Element): string | undefined {
    let current: Element | null = node;
    while (current) {
      if (
        current.namespaceURI === XML_SCHEMA_NS &&
        current.localName === "schema"
      ) {
        const ns = current.getAttribute("targetNamespace");
        return ns || undefined;
      }
      // `Element` is exposed on Window only, and the extension host is a web worker, so an
      // `instanceof Element` here threw `ReferenceError` for every schema it walked. `Node` is not a
      // webworker global either, so `Node.ELEMENT_NODE` cannot name the value below.
      const parent = current.parentNode as Element | null;
      current = parent && parent.nodeType === 1 ? parent : null; // 1 = ELEMENT_NODE
    }
    return undefined;
  }

  private generateDefinitionName(
    prefix: string,
    qName: WsdlQualifiedName,
    context: SchemaBuildContext,
  ): string {
    const ns = qName.namespace
      ? qName.namespace.replace(/[^A-Za-z0-9]+/g, "_")
      : "default";
    let baseName = `${prefix}_${ns}_${qName.name}`.replace(
      /[^A-Za-z0-9_]+/g,
      "_",
    );
    if (!baseName) {
      baseName = `${prefix}_definition`;
    }
    let candidate = baseName;
    let index = 1;
    while (context.definitions[candidate]) {
      candidate = `${baseName}_${index++}`;
    }
    return candidate;
  }

  private makeElementRefKey(qName: WsdlQualifiedName): string {
    return `E|${XmlSchemaStore.buildKey(qName)}`;
  }

  private makeTypeRefKey(qName: WsdlQualifiedName): string {
    return `T|${XmlSchemaStore.buildKey(qName)}`;
  }

  private findFirstChildElement(
    element: Element,
    localName: string,
  ): Element | undefined {
    let current = element.firstChild;
    while (current) {
      if (current.nodeType === 1) {
        const child = current as Element;
        if (
          child.namespaceURI === XML_SCHEMA_NS &&
          child.localName === localName
        ) {
          return child;
        }
      }
      current = current.nextSibling;
    }
    return undefined;
  }

  private forEachChildElement(
    element: Element,
    visitor: (element: Element) => void,
  ) {
    let current = element.firstChild;
    while (current) {
      if (current.nodeType === 1) {
        visitor(current as Element);
      }
      current = current.nextSibling;
    }
  }

  private static buildQualifiedNameKey(qName?: WsdlQualifiedName): string {
    if (!qName) {
      return "";
    }
    return `${qName.namespace ?? ""}#${qName.name}`;
  }
}

class XmlSchemaStore {
  private readonly elementMap = new Map<string, Element>();
  private readonly complexTypeMap = new Map<string, Element>();
  private readonly simpleTypeMap = new Map<string, Element>();
  private readonly groupMap = new Map<string, { element: Element; namespace: string }>();

  constructor(entries: WsdlSchemaEntry[]) {
    const baseUrl = "https://workspace.invalid/";
    const entryUrl = (uri: string) => new URL(uri.split("/").map(encodeURIComponent).join("/"), baseUrl).href;
    const byUri = new Map(entries.filter(({ uri }) => uri !== undefined).map((entry) => [entryUrl(entry.uri!), entry]));
    const visited = new Map<Element, Set<string>>();
    const index = (entry: WsdlSchemaEntry, inheritedNamespace = "") => {
      const namespace = entry.targetNamespace ?? inheritedNamespace;
      const namespaces = visited.get(entry.element) ?? new Set<string>();
      if (namespaces.has(namespace)) {
        return;
      }
      namespaces.add(namespace);
      visited.set(entry.element, namespaces);
      this.indexSchema(entry.element, namespace);
      if (entry.uri !== undefined) {
        this.forEachChildElement(entry.element, (child) => {
          const location = child.getAttribute("schemaLocation");
          if (child.namespaceURI !== XML_SCHEMA_NS || child.localName !== "include" || !location) {
            return;
          }
          const baseUri = resolveElementXmlBase(child, entry.uri!);
          const resolvedPath = baseUri !== null
            ? resolveWorkspaceRelativePath(baseUri, location)
            : null;
          const included = resolvedPath
            ? byUri.get(entryUrl(resolvedPath))
            : byUri.get(new URL(location, entryUrl(entry.uri!)).href);
          if (included && (!included.targetNamespace || included.targetNamespace === namespace)) {
            index(included, namespace);
          }
        });
      }
    };
    entries.forEach((entry) => index(entry));
  }

  getElement(qName: WsdlQualifiedName): Element | undefined {
    const direct = this.elementMap.get(XmlSchemaStore.buildKey(qName));
    if (direct) {
      return direct;
    }
    // fallback by local name
    for (const [key, element] of this.elementMap.entries()) {
      if (key.endsWith(`#${qName.name}`)) {
        return element;
      }
    }
    return undefined;
  }

  getType(
    qName: WsdlQualifiedName,
  ): { kind: "complex" | "simple"; element: Element } | undefined {
    const complex = this.complexTypeMap.get(XmlSchemaStore.buildKey(qName));
    if (complex) {
      return { kind: "complex", element: complex };
    }
    const simple = this.simpleTypeMap.get(XmlSchemaStore.buildKey(qName));
    if (simple) {
      return { kind: "simple", element: simple };
    }
    // fallback search by local name
    for (const [key, element] of this.complexTypeMap.entries()) {
      if (key.endsWith(`#${qName.name}`)) {
        return { kind: "complex", element };
      }
    }
    for (const [key, element] of this.simpleTypeMap.entries()) {
      if (key.endsWith(`#${qName.name}`)) {
        return { kind: "simple", element };
      }
    }
    return undefined;
  }

  getGroup(qName: WsdlQualifiedName): { element: Element; namespace: string } | undefined {
    const direct = this.groupMap.get(XmlSchemaStore.buildKey(qName));
    if (direct) {
      return direct;
    }
    for (const [key, entry] of this.groupMap.entries()) {
      if (key.endsWith(`#${qName.name}`)) {
        return entry;
      }
    }
    return undefined;
  }

  static buildKey(qName: WsdlQualifiedName): string {
    return `${qName.namespace ?? ""}#${qName.name}`;
  }

  private indexSchema(schemaElement: Element, targetNamespace: string): void {
    this.forEachChildElement(schemaElement, (child) => {
      if (child.namespaceURI !== XML_SCHEMA_NS) {
        return;
      }
      const name = child.getAttribute("name");
      if (!name) {
        return;
      }
      const key = XmlSchemaStore.buildKey({ namespace: targetNamespace, name });
      switch (child.localName) {
        case "element":
          if (!this.elementMap.has(key)) {
            this.elementMap.set(key, child);
          }
          break;
        case "complexType":
          if (!this.complexTypeMap.has(key)) {
            this.complexTypeMap.set(key, child);
          }
          break;
        case "simpleType":
          if (!this.simpleTypeMap.has(key)) {
            this.simpleTypeMap.set(key, child);
          }
          break;
        case "group":
          if (!this.groupMap.has(key)) {
            this.groupMap.set(key, { element: child, namespace: targetNamespace });
          }
          break;
        default:
          break;
      }
    });
  }

  private forEachChildElement(
    element: Element,
    visitor: (element: Element) => void,
  ) {
    let current = element.firstChild;
    while (current) {
      if (current.nodeType === 1) {
        visitor(current as Element);
      }
      current = current.nextSibling;
    }
  }
}
