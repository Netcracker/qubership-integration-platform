import { SoapSpecificationParser } from "../../../src/web/api-services/parsers/SoapSpecificationParser";

function twoBindingWsdl(bindingsFirst: "id-first" | "name-first"): string {
  const idBinding = `
  <wsdl:portType name="IdPort">
    <wsdl:operation name="Read">
      <wsdl:input message="tns:ReadByIdMsg"/>
      <wsdl:output message="tns:ReadRespMsg"/>
    </wsdl:operation>
  </wsdl:portType>
  <wsdl:binding name="IdBinding" type="tns:IdPort">
    <soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/>
    <wsdl:operation name="Read">
      <soap:operation soapAction="ReadById"/>
      <wsdl:input><soap:body use="literal"/></wsdl:input>
      <wsdl:output><soap:body use="literal"/></wsdl:output>
    </wsdl:operation>
  </wsdl:binding>`;

  const nameBinding = `
  <wsdl:portType name="NamePort">
    <wsdl:operation name="Read">
      <wsdl:input message="tns:ReadByNameMsg"/>
      <wsdl:output message="tns:ReadRespMsg"/>
    </wsdl:operation>
  </wsdl:portType>
  <wsdl:binding name="NameBinding" type="tns:NamePort">
    <soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/>
    <wsdl:operation name="Read">
      <soap:operation soapAction="ReadByName"/>
      <wsdl:input><soap:body use="literal"/></wsdl:input>
      <wsdl:output><soap:body use="literal"/></wsdl:output>
    </wsdl:operation>
  </wsdl:binding>`;

  return `<?xml version="1.0" encoding="UTF-8"?>
<wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
  xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
  xmlns:xsd="http://www.w3.org/2001/XMLSchema"
  xmlns:tns="urn:billing"
  targetNamespace="urn:billing">
  <wsdl:types>
    <xsd:schema targetNamespace="urn:billing">
      <xsd:element name="OrderById" type="xsd:int"/>
      <xsd:element name="OrderByName" type="xsd:string"/>
      <xsd:element name="OrderResp" type="xsd:string"/>
    </xsd:schema>
  </wsdl:types>
  <wsdl:message name="ReadByIdMsg"><wsdl:part name="body" element="tns:OrderById"/></wsdl:message>
  <wsdl:message name="ReadByNameMsg"><wsdl:part name="body" element="tns:OrderByName"/></wsdl:message>
  <wsdl:message name="ReadRespMsg"><wsdl:part name="body" element="tns:OrderResp"/></wsdl:message>
  ${bindingsFirst === "id-first" ? idBinding + nameBinding : nameBinding + idBinding}
</wsdl:definitions>`;
}

describe("SoapSpecificationParser.createOperationsFromWsdl", () => {
  it.each([
    ["IdBinding before NameBinding", "id-first", "OrderByName", "OrderById"],
    ["NameBinding before IdBinding", "name-first", "OrderById", "OrderByName"],
  ] as const)(
    "preserves name-based projection by default and exposes both bindings when distinctBindings is set (%s)",
    async (_label, order, expectedDefaultElement, expectedFirstDistinctElement) => {
      const parsed = await SoapSpecificationParser.parseWsdlContent(twoBindingWsdl(order));

      const defaultOps = SoapSpecificationParser.createOperationsFromWsdl(parsed, "billing");
      expect(defaultOps).toHaveLength(1);
      expect(defaultOps[0].id).toBe("billing-Read");
      expect(JSON.stringify(defaultOps[0].requestSchema)).toContain(expectedDefaultElement);

      const distinctOps = SoapSpecificationParser.createOperationsFromWsdl(parsed, "billing", {
        distinctBindings: true,
      });
      expect(distinctOps).toHaveLength(2);
      expect(distinctOps.map(({ id }) => id)).toEqual(["billing-Read", "billing-Read-1"]);
      expect(JSON.stringify(distinctOps[0].requestSchema)).toContain(expectedFirstDistinctElement);
      expect(JSON.stringify(distinctOps[1].requestSchema)).toContain(expectedDefaultElement);
    },
  );
});

describe("SoapSpecificationParser strict xml:base resolution (F343)", () => {
  const orderXsd = `<?xml version="1.0" encoding="UTF-8"?>
<xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema"
            targetNamespace="http://orders.qip.test/"
            elementFormDefault="qualified">
  <xsd:element name="Order" type="xsd:integer"/>
</xsd:schema>`;

  const buildWsdl = (schemaAttrs: string, includeAttrs: string) => `<?xml version="1.0" encoding="UTF-8"?>
<wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
                  xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
                  xmlns:xsd="http://www.w3.org/2001/XMLSchema"
                  xmlns:tns="http://orders.qip.test/"
                  targetNamespace="http://orders.qip.test/">
  <wsdl:types>
    <xsd:schema targetNamespace="http://orders.qip.test/" elementFormDefault="qualified"${schemaAttrs}>
      <xsd:include${includeAttrs}/>
    </xsd:schema>
  </wsdl:types>
  <wsdl:message name="OrderReq"><wsdl:part name="body" element="tns:Order"/></wsdl:message>
  <wsdl:message name="OrderResp"><wsdl:part name="body" element="tns:Order"/></wsdl:message>
  <wsdl:portType name="OrdersPortType">
    <wsdl:operation name="GetOrder">
      <wsdl:input message="tns:OrderReq"/>
      <wsdl:output message="tns:OrderResp"/>
    </wsdl:operation>
  </wsdl:portType>
  <wsdl:binding name="OrdersBinding" type="tns:OrdersPortType">
    <soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/>
    <wsdl:operation name="GetOrder">
      <soap:operation soapAction="urn:GetOrder"/>
      <wsdl:input><soap:body use="literal"/></wsdl:input>
      <wsdl:output><soap:body use="literal"/></wsdl:output>
    </wsdl:operation>
  </wsdl:binding>
</wsdl:definitions>`;

  it("resolves xs:include against inherited xml:base on xs:schema in strict mode", async () => {
    const parsed = await SoapSpecificationParser.parseWsdlContent(
      buildWsdl(' xml:base="types/"', ' schemaLocation="order.xsd"'),
      {
        fileName: "orders.wsdl",
        additionalDocuments: [{ uri: "types/order.xsd", content: orderXsd }],
        requireImports: true,
        strictRelativePaths: true,
      },
    );
    const [op] = SoapSpecificationParser.createOperationsFromWsdl(parsed, "orders");
    const xmlSchema = op.requestSchema["application/xml"];
    const orderRef = xmlSchema.properties.Order.$ref.replace("#/definitions/", "");
    expect(xmlSchema.definitions[orderRef]).toMatchObject({ type: "integer" });
  });

  it("resolves xml:base on xs:include itself and decodes %20 segments", async () => {
    const parsed = await SoapSpecificationParser.parseWsdlContent(
      buildWsdl("", ' xml:base="my%20types/" schemaLocation="order%20v1.xsd"'),
      {
        fileName: "orders.wsdl",
        additionalDocuments: [{ uri: "my types/order v1.xsd", content: orderXsd }],
        requireImports: true,
        strictRelativePaths: true,
      },
    );
    const [op] = SoapSpecificationParser.createOperationsFromWsdl(parsed, "orders");
    const xmlSchema = op.requestSchema["application/xml"];
    const orderRef = xmlSchema.properties.Order.$ref.replace("#/definitions/", "");
    expect(xmlSchema.definitions[orderRef]).toMatchObject({ type: "integer" });
  });

  it.each([
    [".", "nested/order.xsd"],
    ["..", "order.xsd"],
  ])("keeps xml:base %s as a directory", async (base, schemaPath) => {
    const parsed = await SoapSpecificationParser.parseWsdlContent(
      buildWsdl(` xml:base="${base}"`, ' schemaLocation="order.xsd"'),
      {
        fileName: "nested/orders.wsdl",
        additionalDocuments: [{ uri: schemaPath, content: orderXsd }],
        requireImports: true,
        strictRelativePaths: true,
      },
    );

    const [operation] = SoapSpecificationParser.createOperationsFromWsdl(parsed, "orders");
    const schema = operation.requestSchema["application/xml"];
    expect(Object.values(schema.definitions)).toContainEqual({ type: "integer" });
  });

  it("still rejects a companion at an unrelated path in strict mode", async () => {
    await expect(
      SoapSpecificationParser.parseWsdlContent(
        buildWsdl("", ' schemaLocation="order.xsd"'),
        {
          fileName: "orders.wsdl",
          additionalDocuments: [{ uri: "examples/order.xsd", content: orderXsd }],
          requireImports: true,
          strictRelativePaths: true,
        },
      ),
    ).rejects.toThrow(/Missing WSDL source "order\.xsd" referenced by "orders\.wsdl"/);
  });
});
