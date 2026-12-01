import { readFileSync } from "fs";
import * as path from "path";
import type { ExtensionContext } from "vscode";
import * as yaml from "yaml";
import { workspaceTree } from "../../fake-vscode";
import type { FrozenIds } from "../../helpers/freezeSourceIds";
import {
  errorMessagesShown,
  expectedServiceTree,
  fixtureFile,
  fixtureText,
  goldenTree,
  postImportGroup,
  resetImportWorkspace,
  serializedFile,
} from "../../helpers/importHarness";
import { seedServiceDocument } from "../../helpers/seedServiceDocument";
import { getApiResponse } from "../../../src/web/response/apiRouter";

// The seeded service and the frozen prefix are this protocol's own: the goldens are imported into
// one catalog in parallel at level 3, so a shared source or environment id would collide.
const SERVICE_ID = "0ae10000-0000-4000-8000-000000000000";
const ID_PREFIX = "0ae1d0c5";

const GROUP_NAME = "orders";
const GROUP_ID = `${SERVICE_ID}-${GROUP_NAME}`;
const SPECIFICATION_ID = `${GROUP_ID}-1.0.0`;
const SERVICE_DIR = `services/${SERVICE_ID}`;

const GOLDEN_DIR = path.join(__dirname, "../../../src/web/test/golden/import/openapi");

const DOCUMENT = "orders-openapi.yaml";

describe("the OpenAPI import", () => {
  let frozen: FrozenIds;

  beforeEach(() => {
    frozen = resetImportWorkspace(ID_PREFIX);
  });

  afterEach(() => {
    frozen.restore();
  });

  test("imports two independent OpenAPI versions together", async () => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const source = fixtureText(DOCUMENT);
    const result = await postImportGroup(serviceFile, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [
        serializedFile(DOCUMENT, source),
        serializedFile("orders-v2.yaml", source.replace("1.0.0", "2.0.0")),
      ],
    });

    expect(result.warningMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const versions = Object.entries(workspaceTree())
      .filter(([name]) => name.endsWith(".api.cip.yaml"))
      .map(([, document]) => yaml.parse(document).content.version);
    expect(versions.sort()).toEqual(["1.0.0", "2.0.0"]);
  });

  test.each([
    { rootServer: "https://orders.example.test", expected: ["https://orders.example.test"] },
    { rootServer: undefined, expected: [] },
  ])("uses the OpenAPI root's servers ($rootServer)", async ({ rootServer, expected }) => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const directory = path.resolve(
      __dirname,
      "../../../../schemas/src/test/resources/conformance/openapi31-linked-documents",
    );
    const source = (name: string, server?: string) => {
      const text = readFileSync(path.join(directory, name), "utf8");
      return serializedFile(name, server
        ? text.replace(/^paths:/m, `servers:\n  - url: ${server}\npaths:`)
        : text);
    };
    const result = await postImportGroup(serviceFile, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [source("shared.yaml", "https://shared.example.test"), source("source.input.yaml", rootServer)],
    });

    expect(result.warningMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const tree = workspaceTree();
    const api = yaml.parse(tree[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`]);
    expect(api.content.specifications.find((file: { isRoot: boolean }) => file.isRoot).name)
      .toBe("source.input.yaml");
    expect(api.content.operations).toEqual([expect.objectContaining({ name: "readOrder" })]);
    const service = yaml.parse(tree[`${SERVICE_DIR}/${SERVICE_ID}.service.cip.yaml`]);
    const environments = service.content.environments ?? [];
    expect(environments.map(({ address }: { address: string }) => address)).toEqual(expected);
    if (expected.length) {
      expect(service.content.activeEnvironmentId).toBe(environments[0].id);
    }
  });

  test("writes the golden tree for an OpenAPI document", async () => {
    const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });

    const result = await getApiResponse(
      {
        type: "importSpecificationGroup",
        payload: {
          systemId: SERVICE_ID,
          name: GROUP_NAME,
          files: [fixtureFile(DOCUMENT, "application/yaml")],
        },
      } as any,
      serviceFileUri,
      {} as ExtensionContext,
    );

    expect(result).toEqual({
      id: `${ID_PREFIX}-0000-4000-8000-000000000001`,
      specificationGroupId: GROUP_ID,
      done: true,
    });
    // A fully successful import shows the user nothing, so a regression that turns a logged failure
    // into a dialog changes no byte on disk and would otherwise pass.
    expect(errorMessagesShown()).toEqual([]);

    // The written documents, read ahead of the byte comparison: a changed operation then fails here,
    // naming the operation, rather than inside a whole-tree diff.
    const tree = workspaceTree();
    const specification = yaml.parse(
      tree[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`],
    );
    expect(
      specification.content.operations.map((operation: any) => [
        operation.name,
        operation.method,
        operation.path,
      ]),
    ).toEqual([
      ["listOrders", "get", "/orders"],
      ["createOrder", "post", "/orders"],
      ["getOrder", "get", "/orders/{orderId}"],
    ]);

    // The environment the `servers` entry produced, which is what sets this golden apart from the
    // GraphQL one.
    const service = yaml.parse(tree[`${SERVICE_DIR}/${SERVICE_ID}.service.cip.yaml`]);
    expect(service.content.environments).toHaveLength(1);
    expect(service.content.environments[0].address).toBe("http://orders.qip.test/api/v1");
    expect(service.content.environments[0].name).toBe("Orders test stand");
    expect(service.content.activeEnvironmentId).toBe(
      `${ID_PREFIX}-0000-4000-8000-000000000003`,
    );

    const golden = goldenTree(GOLDEN_DIR);
    expect(tree).toEqual(expectedServiceTree(SERVICE_DIR, golden));

    // The source file is copied through `file.text()` and re-encoded, so the golden copy of it has
    // to equal the fixture: a transformation on the way would otherwise be frozen into the golden
    // and never noticed.
    expect(golden[`resources/source-${SPECIFICATION_ID}/${DOCUMENT}`]).toBe(
      fixtureText(DOCUMENT),
    );

    expect(frozen.issued).toHaveLength(3);
  });
});
