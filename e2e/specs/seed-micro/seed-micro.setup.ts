/**
 * Imports the micro copy of the corpus and deploys it to a micro domain of its own, before
 * `runtime-micro` reads it.
 *
 * A project apart from `seed`: every micro chain loads into one Integration, and one chain that fails
 * to load takes the pod down, which here fails `runtime-micro` and nothing else. Collected by
 * `testMatch: /.*\.setup\.ts$/` on the `seed-micro` project, for the reason `seed.setup.ts` gives.
 */
import { test } from "../../support/fixtures.js";
import { externalSettings } from "../../env/external-settings.js";
import { checkDeploymentDomain } from "../../support/test-deployment.js";
import { checkServiceHealth } from "../../env/external-run.js";
import { corpusChainNames, corpusRequestTimeout, MICRO_READY_TIMEOUT, seedMicroCorpus } from "../../support/corpus.js";

/**
 * The import and the deploy, each a request sized on the corpus, then the route poll, plus a minute
 * for the services and the logging properties.
 */
const SEED_MICRO_TIMEOUT = 2 * corpusRequestTimeout(corpusChainNames().length) + MICRO_READY_TIMEOUT + 60_000;

test(
  "the micro copy of the corpus is imported, deployed to a micro domain, and answering",
  { tag: ["@catalog", "@engine"] },
  async ({ catalog, env, run }, info) => {
    test.setTimeout(SEED_MICRO_TIMEOUT);
    const settings = externalSettings();
    const micro = settings?.micro;
    if (micro) {
      await env.engineLogs(new Date().toISOString());
      await checkServiceHealth(info.project, settings, ["runtime-catalog", "sessions-management", "testing-service"]);
      await checkDeploymentDomain(catalog, settings.deployment!);
    }
    const { corpus, readyMs } = await seedMicroCorpus(catalog, env, run, micro?.domain);
    if (micro) await env.engineLogs(new Date().toISOString());
    console.log(
      `[seed-micro] ${corpus.chains.length} chains answering on micro domain ${corpus.domain} for ` +
        `run ${run}, ${(readyMs / 1000).toFixed(1)} s after the deploy`,
    );
  },
);
