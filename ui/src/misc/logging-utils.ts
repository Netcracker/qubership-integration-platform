import {
  ChainRuntimeConfiguration,
  ChainRuntimeConfigurations,
} from "../api/apiTypes.ts";

export function pickChainRuntimeConfiguration(
  settings: ChainRuntimeConfigurations | null | undefined,
): ChainRuntimeConfiguration | undefined {
  if (!settings) {
    return undefined;
  }
  return settings.custom ?? settings.consulDefault ?? settings.fallbackDefault;
}
