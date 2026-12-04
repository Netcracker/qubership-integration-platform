/**
 * Imports the frozen .qip.yaml catalog export, then checks the API documents and source bytes
 * written by the current export. The dotted group and version names exercise filename discovery.
 */
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import yaml from "js-yaml";
import { currentMigrationVersions, floorKey } from "../../fixtures/archives/frozen.js";
import { SCHEMA_BASE_URL } from "../../registry/discriminators.js";
import { test, expect } from "../../support/fixtures.js";
import { leftBehind } from "../../support/teardown.js";
import { expectImportedServices } from "../../support/service-import.js";
import { entryNames, entryText } from "../../support/zip.js";

const ARCHIVE = path.resolve(
  path.dirname(fileURLToPath(import.meta.url)),
  "../../fixtures/services/service-roundtrip.zip",
);

const EXTERNAL = "d8b55b04-61a5-4996-b275-f791a3af111a";
const INTERNAL = "3b2e9742-139c-4750-bb76-adaf1cc9e3f0";
const IMPLEMENTED = "16e4e3c2-4023-4e17-8a5f-b723ef7819bb";
const IDS = [EXTERNAL, INTERNAL, IMPLEMENTED].sort();

const DOTTED_GROUP = `${EXTERNAL}-r6-adj.dotted.grp`;
const ORDERS_GROUP = `${INTERNAL}-orders`;

/** Every entry the committed archive holds, spelled out so a regenerated archive shows in review. */
const ENTRIES = [
  `services/${EXTERNAL}/${EXTERNAL}.service.qip.yaml`,
  `services/${EXTERNAL}/${DOTTED_GROUP}.specification-group.qip.yaml`,
  `services/${EXTERNAL}/${DOTTED_GROUP}-1.0.0.specification.qip.yaml`,
  `services/${EXTERNAL}/${DOTTED_GROUP}-2.0.0.specification.qip.yaml`,
  `services/${EXTERNAL}/resources/source-${DOTTED_GROUP}-1.0.0/widgets.openapi.yaml`,
  `services/${EXTERNAL}/resources/source-${DOTTED_GROUP}-2.0.0/widgets-v2.openapi.yaml`,
  `services/${INTERNAL}/${INTERNAL}.service.qip.yaml`,
  `services/${INTERNAL}/${ORDERS_GROUP}.specification-group.qip.yaml`,
  `services/${INTERNAL}/${ORDERS_GROUP}-1.0.0.specification.qip.yaml`,
  `services/${INTERNAL}/resources/source-${ORDERS_GROUP}-1.0.0/orders.openapi.yaml`,
  `services/${IMPLEMENTED}/${IMPLEMENTED}.service.qip.yaml`,
].sort();

function exportedEntry(entry: string): string {
  return entry
    .replace(/\.specification-group\.qip\.yaml$/, ".api-group.qip.yaml")
    .replace(/\.specification\.qip\.yaml$/, ".api.qip.yaml")
    .replace(/\.qip\.yaml$/, ".cip.yaml");
}

interface LegacyDocument {
  id: string;
  name: string;
  content: Record<string, unknown> & {
    parentId?: string;
    integrationSystemType?: string;
    operations?: Array<{ id: string; name: string; path: string; method: string }>;
    specificationSources?: Array<{ id: string; name: string; fileName: string; mainSource: boolean; sourceHash: string }>;
  };
}

interface ServiceWant {
  name: string;
  type: string;
  /** Group id to the group's name and the ids of its specifications. */
  groups: Record<string, { name: string; models: string[] }>;
}

/** What each service holds after the import. */
const EXPECTED: Record<string, ServiceWant> = {
  [EXTERNAL]: {
    name: "e2e-service-roundtrip-external",
    type: "EXTERNAL",
    groups: {
      [DOTTED_GROUP]: { name: "r6-adj.dotted.grp", models: [`${DOTTED_GROUP}-1.0.0`, `${DOTTED_GROUP}-2.0.0`] },
    },
  },
  [INTERNAL]: {
    name: "e2e-service-roundtrip-internal",
    type: "INTERNAL",
    groups: { [ORDERS_GROUP]: { name: "orders", models: [`${ORDERS_GROUP}-1.0.0`] } },
  },
  [IMPLEMENTED]: { name: "e2e-service-roundtrip-implemented", type: "IMPLEMENTED", groups: {} },
};

test.describe("service round trip", { tag: ["@catalog"] }, () => {
  // The archive carries the dotted entry names the header describes.
  test("the committed export imports back with every specification", async ({ catalog }) => {
    const committed = fs.readFileSync(ARCHIVE);
    expect(await entryNames(committed)).toEqual(ENTRIES);

    try {
      // Delete before importing: over a live id the import is an update, and every read below would
      // hold without the archive having been read.
      for (const id of IDS) {
        if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
      }

      const response = await catalog.importArchive("/v1/import/system", committed, "services.zip");
      await expectImportedServices(response, IDS.map((id) => ({ id, name: EXPECTED[id].name })));

      for (const id of IDS) {
        const want = EXPECTED[id];
        const system = await catalog.getSystem(id);
        expect({ name: system.name, type: system.type }, id).toEqual({ name: want.name, type: want.type });

        const groups = await catalog.listSpecificationGroups(id);
        expect(
          groups.map((group) => ({ id: group.id, name: group.name })).sort((a, b) => a.id.localeCompare(b.id)),
          `the specification groups of ${id}`,
        ).toEqual(Object.entries(want.groups).map(([groupId, group]) => ({ id: groupId, name: group.name })));

        for (const [groupId, group] of Object.entries(want.groups)) {
          const models = (await catalog.listModels(groupId)).map((model) => model.id).sort();
          expect(models, `the specifications of ${groupId}`).toEqual(group.models);
        }
      }

      const exported = await catalog.exportSystems(IDS);
      expect(await entryNames(exported)).toEqual(ENTRIES.map(exportedEntry).sort());
      for (const entry of ENTRIES) {
        const actual = await entryText(exported, exportedEntry(entry));
        const original = await entryText(committed, entry);
        if (!entry.endsWith(".qip.yaml")) {
          expect(actual, entry).toBe(original);
          continue;
        }

        const { id, name, content } = yaml.load(original) as LegacyDocument;
        const doc = yaml.load(actual);
        if (entry.endsWith(".service.qip.yaml")) {
          const { integrationSystemType, ...kept } = content;
          expect(doc, entry).toEqual({
            id, name, $schema: `${SCHEMA_BASE_URL}${integrationSystemType?.toLowerCase()}-service`,
            content: { ...kept, migrations: floorKey(currentMigrationVersions("service")) },
          });
        } else if (entry.endsWith(".specification-group.qip.yaml")) {
          const serviceId = content.parentId!;
          expect(doc, entry).toMatchObject({
            id, name, $schema: `${SCHEMA_BASE_URL}api-group`,
            content: { ...content, apis: EXPECTED[serviceId].groups[id].models },
          });
        } else {
          expect(doc, entry).toMatchObject({
            id, name, $schema: `${SCHEMA_BASE_URL}api`,
            content: {
              version: content.version,
              deprecated: content.deprecated,
              specificationType: "openapi",
              specifications: content.specificationSources?.map(({ id, name, fileName, mainSource, sourceHash }) =>
                ({ id, name, sourceHash, filePath: fileName, isRoot: mainSource })),
              operations: content.operations?.map(({ id, name, method, path }) =>
                ({ id, name, path, type: "openapi", method: method.toLowerCase() })),
            },
          });
        }
      }
    } finally {
      // Deletes every fixed id rather than a listing, so a failed read cannot replace the case's own failure.
      for (const id of IDS) await catalog.deleteSystem(id).catch(leftBehind(`service ${id}`));
    }
  });
});
