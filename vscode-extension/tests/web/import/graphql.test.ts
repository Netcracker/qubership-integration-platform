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

// The seeded service and the frozen prefix are this protocol's own: the goldens are imported
// into one catalog in parallel at level 3, so a shared source id would collide.
const SERVICE_ID = "9f410000-0000-4000-8000-000000000000";
const ID_PREFIX = "9f41a8b0";

const GROUP_NAME = "orders";
const GROUP_ID = `${SERVICE_ID}-${GROUP_NAME}`;
const SPECIFICATION_ID = `${GROUP_ID}-1.0.0`;
const SERVICE_DIR = `services/${SERVICE_ID}`;

const GOLDEN_DIR = path.join(__dirname, "../../../src/web/test/golden/import/graphql");

const SCHEMA = "orders.graphql";

describe("the GraphQL import", () => {
  let frozen: FrozenIds;

  beforeEach(() => {
    frozen = resetImportWorkspace(ID_PREFIX);
  });

  afterEach(() => {
    frozen.restore();
  });

  test("writes the golden tree for a schema file", async () => {
    const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });

    const result = await getApiResponse(
      {
        type: "importSpecificationGroup",
        payload: {
          systemId: SERVICE_ID,
          name: GROUP_NAME,
          files: [fixtureFile(SCHEMA)],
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
      specification.content.operations.map((operation: any) => [operation.name, operation.operationType]),
    ).toEqual([
      ["orders", "query"],
      ["order", "query"],
      ["createOrder", "mutation"],
    ]);

    // The two fields that set this golden's service file apart from the SOAP and gRPC ones.
    const service = yaml.parse(tree[`${SERVICE_DIR}/${SERVICE_ID}.service.cip.yaml`]);
    expect(service.content.environments).toBeUndefined();
    expect(service.content.activeEnvironmentId).toBeUndefined();

    const golden = goldenTree(GOLDEN_DIR);
    expect(tree).toEqual(expectedServiceTree(SERVICE_DIR, golden));

    // The source file is copied through `file.text()` and re-encoded, so the golden copy of it has
    // to equal the fixture: a transformation on the way would otherwise be frozen into the golden
    // and never noticed.
    expect(golden[`resources/source-${SPECIFICATION_ID}/${SCHEMA}`]).toBe(fixtureText(SCHEMA));

    expect(frozen.issued).toHaveLength(2);
  });

  // `.graphqls` is the other SDL extension. The picker has always offered it and the catalog has
  // always accepted it — `ProtocolExtractionService` reads `graphql` and `graphqls` alike — while
  // the extension used to omit it from protocol and specification detection. The file therefore took
  // `Unsupported specification format: unable to detect protocol`, since an SDL document parses as
  // neither JSON nor YAML and nothing else detects it.
  //
  // No second golden: the bytes are the ones above, apart from the file name and the `sourceHash`
  // of a source whose text is identical. The operations are what proves the file reached
  // `GraphQLSpecificationParser` rather than a fallback.
  test("imports a .graphqls schema, the other SDL extension", async () => {
    const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });

    const result = await postImportGroup(serviceFileUri, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [serializedFile("orders.graphqls", fixtureText(SCHEMA))],
    });

    expect(result).toEqual({
      id: `${ID_PREFIX}-0000-4000-8000-000000000001`,
      specificationGroupId: GROUP_ID,
      done: true,
    });
    expect(errorMessagesShown()).toEqual([]);

    const tree = workspaceTree();
    const specification = yaml.parse(
      tree[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`],
    );
    expect(specification.content.operations.map((operation: any) => operation.name)).toEqual([
      "orders",
      "order",
      "createOrder",
    ]);
    expect(Object.keys(tree)).toContain(
      `${SERVICE_DIR}/resources/source-${SPECIFICATION_ID}/orders.graphqls`,
    );
  });

  // The mapper's "Load schema" dialog sends this for a GraphQL service-call element. The router
  // used to have no case for it, so the dialog received an undefined schema.
  test("returns the imported schema as the specification's main source", async () => {
    const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });
    await postImportGroup(serviceFileUri, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [fixtureFile(SCHEMA)],
    });

    const source = await getApiResponse(
      { type: "getSpecificationModelSource", payload: SPECIFICATION_ID } as any,
      serviceFileUri,
      {} as ExtensionContext,
    );

    expect(source).toBe(fixtureText(SCHEMA));
  });
});
