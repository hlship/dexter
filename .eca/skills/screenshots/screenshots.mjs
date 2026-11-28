// Captures the README screenshots (overview, tabs, compatible-deps) from a running dexter.
//
//   node screenshots.mjs [base-url] [output-dir]
//
// base-url    where dexter is serving (default http://localhost:10240/)
// output-dir  where the PNGs are written (default: the current directory)
//
// Requires `puppeteer-core` (npm install it next to a copy of this script; see SKILL.md) and
// Chrome (override the location with the CHROME environment variable).
//
// The data shown must be dexter's own dependencies with the dev and test aliases (so that
// ring/ring-core and its neighbors are present).  Pages are captured at 2x, without any browser
// window frame.  Exits non-zero, saying what was wrong, if the page isn't in the expected state.

import puppeteer from "puppeteer-core";

const [baseUrl = "http://localhost:10240/", outDir = "."] = process.argv.slice(2);
const chrome = process.env.CHROME ||
  "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome";

const VIEWPORT = { width: 1400, height: 900, deviceScaleFactor: 2 };
const PROPERTIES_PANEL_WIDTH = 320; // w-80: the graph ends this far from the right edge

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function fail(message) {
  console.error(`screenshots: ${message}`);
  process.exitCode = 1;
}

const browser = await puppeteer.launch({ executablePath: chrome, headless: "new" });

async function freshPage() {
  const page = await browser.newPage();
  await page.setViewport(VIEWPORT);
  page.on("pageerror", (e) => fail(`page error: ${e.message.slice(0, 200)}`));
  await page.goto(baseUrl);
  await sleep(2500); // first render, arrows, and the first animation
  return page;
}

// Navigates the active tab to an artifact using the search field
async function select(page, text) {
  await page.click("#artifact-search");
  await page.type("#artifact-search", text);
  await page.keyboard.press("Enter");
  await sleep(2200); // render + animation
}

async function clickText(page, text) {
  const matches = await page.$$(`xpath/.//*[normalize-space(text())="${text}"]`);
  if (matches.length === 0) throw new Error(`nothing on the page with the text "${text}"`);
  await matches[0].click();
  await sleep(2200);
}

const panelText = (page) =>
  page.evaluate(() => document.querySelector(".w-80")?.innerText ?? "");

try {
  // 1. overview: ring/ring-core, with size bars and the properties panel
  {
    const page = await freshPage();
    await select(page, "ring/ring-core");
    if (!(await panelText(page)).includes("ring-core"))
      fail("overview: ring/ring-core is not selected (is this dexter's own project data?)");
    await page.screenshot({ path: `${outDir}/overview.png` });
    await page.close();
  }

  // 2. tabs: dexter | dynamic-alpha/hyper | ring/ring-core (active), cropped to the graph
  {
    const page = await freshPage();
    await select(page, "dynamic-alpha/hyper");
    await clickText(page, "Open in new tab");
    await select(page, "ring/ring-core");
    await clickText(page, "Open in new tab");
    const tabs = await page.evaluate(() =>
      [...document.querySelectorAll(".border-b-2")].map((e) => e.innerText.replace(/[×\s]+/g, " ").trim()));
    if (tabs.length !== 3) fail(`tabs: expected 3 tabs, found ${JSON.stringify(tabs)}`);
    await page.screenshot({
      path: `${outDir}/tabs.png`,
      clip: { x: 0, y: 0, width: VIEWPORT.width - PROPERTIES_PANEL_WIDTH, height: 820 },
    });
    await page.close();
  }

  // 3. the Compatible Dependencies popup, cropped to the dialog plus a margin
  {
    const page = await freshPage();
    const buttons = await page.$$('xpath/.//button[contains(., "compatible") and not(contains(., "incompatible"))]');
    if (buttons.length === 0) throw new Error("no 'compatible' indicator in the footer");
    await buttons[0].click();
    await sleep(1500);
    const box = await page.evaluate(() => {
      const r = document.querySelector(".modal-open .modal-box")?.getBoundingClientRect();
      return r && { x: r.x, y: r.y, width: r.width, height: r.height };
    });
    if (!box) throw new Error("the popup did not open");
    const margin = 60;
    const x = Math.max(0, box.x - margin);
    const y = Math.max(0, box.y - margin);
    await page.screenshot({
      path: `${outDir}/compatible-deps.png`,
      clip: {
        x, y,
        width: box.width + 2 * margin,
        height: Math.min(VIEWPORT.height - y, box.height + 2 * margin),
      },
    });
    await page.close();
  }
} catch (e) {
  fail(e.message);
} finally {
  await browser.close();
}
