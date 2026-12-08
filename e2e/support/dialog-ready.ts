import type { Locator } from "@playwright/test";

/** Waits for the opening animation that can move a button between pointer-down and pointer-up. */
export async function waitForDialogReady(dialog: Locator): Promise<void> {
  const timeout = 10_000;
  await dialog.waitFor({ state: "visible" });
  await dialog.evaluate((element, timeout) => new Promise<void>((resolve, reject) => {
    const deadline = performance.now() + timeout;
    const check = () => {
      if (getComputedStyle(element).opacity === "1" && element.getAnimations().every((animation) => animation.playState === "finished")) {
        resolve();
      } else if (performance.now() >= deadline) {
        reject(new Error("The dialog did not finish its opening animation."));
      } else {
        requestAnimationFrame(check);
      }
    };
    check();
  }), timeout);
}
