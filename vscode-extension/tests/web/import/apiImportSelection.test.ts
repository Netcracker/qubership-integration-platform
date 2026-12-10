import { parse } from "yaml";
import { workspaceTree } from "../../fake-vscode";
import { fixtureText, postImportGroup, resetImportWorkspace, serializedFile } from "../../helpers/importHarness";
import { seedServiceDocument, serviceFilePath } from "../../helpers/seedServiceDocument";
import { ApiSpecificationType } from "../../../src/web/api-services/importApiTypes";

test.each([ApiSpecificationType.KAFKA, ApiSpecificationType.AMQP])(
  "imports unrestricted AsyncAPI 3 using the service transport %s",
  async (protocol) => {
    const frozen = resetImportWorkspace("ec12f60b");
    try {
      const id = "39dc0000-0000-4000-8000-000000000000";
      const service = seedServiceDocument({ id, protocol });
      const content = `
asyncapi: 3.0.0
info: { title: Orders, version: '1.0.0' }
servers:
  kafkaServer: { host: 'kafka.example.test:9092', protocol: kafka }
  amqpServer: { host: 'amqp.example.test:5672', protocol: amqp }
channels:
  orders:
    address: orders
    messages: { Order: { payload: { type: string } } }
operations:
  writeOrders: { action: send, channel: { $ref: '#/channels/orders' } }
`;
      const result = await postImportGroup(service, {
        systemId: id,
        name: "orders",
        files: [serializedFile("orders.yaml", content)],
      });
      expect({
        error: result.errorMessage,
        apiFiles: Object.keys(workspaceTree()).filter((path) => path.endsWith(".api.cip.yaml")),
      }).toEqual({
        error: undefined,
        apiFiles: [`services/${id}/${id}-orders-1.0.0.api.cip.yaml`],
      });
    } finally {
      frozen.restore();
    }
  },
);

test.each([true, false])("uses the first selected WSDL for the internal environment (second endpoint: %s)", async (hasEndpoint) => {
  const frozen = resetImportWorkspace("996c4e95");
  try {
    const id = "11b50000-0000-4000-8000-000000000000";
    const service = seedServiceDocument({ id });
    const first = fixtureText("orders.wsdl")
      .replace(/^[ \t]*<xsd:import .*?\/>\r?\n/m, "")
      .replace(/^[ \t]*<xsd:element name="shippingAddress".*?\/>\r?\n/m, "");
    const second = first.replace(/orders\.qip\.test/g, "preview.qip.test");
    const result = await postImportGroup(service, {
      systemId: id,
      name: "Orders",
      files: [
        serializedFile("orders.wsdl", first),
        serializedFile("orders-v2.0.0.wsdl", hasEndpoint ? second : second.replace(/<wsdl:service[\s\S]*?<\/wsdl:service>/, "")),
      ],
    });
    const tree = workspaceTree();
    const versions = Object.keys(tree).filter((path) => /\.(api|specification)\.cip\.yaml$/.test(path));
    expect(result.warningMessage).toBeUndefined();
    expect(versions).toHaveLength(2);
    expect(parse(tree[serviceFilePath(id)]).content.environments?.[0]?.address)
      .toBe("http://orders.qip.test:8080/orders");
  } finally {
    frozen.restore();
  }
});
