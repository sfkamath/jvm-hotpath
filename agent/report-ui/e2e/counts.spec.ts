import { test, expect } from '@playwright/test';
import path from 'path';

const projectRoot = path.resolve(process.cwd(), '../../');
const emptyReport = path.join(
  projectRoot,
  'agent/target/classes/io/github/sfkamath/jvmhotpath/report-template.html'
);

const reports = [
  {
    name: 'Spring',
    path: path.join(projectRoot, 'integration-tests-spring/target/site/jvm-hotpath/execution-report.html')
  },
  {
    name: 'Micronaut',
    path: path.join(projectRoot, 'integration-tests-micronaut/target/site/jvm-hotpath/execution-report.html')
  }
];

for (const report of reports) {
  test(`should show execution counts in the file tree for ${report.name}`, async ({ page }) => {
    const fileUrl = `file://${report.path}`;
    await page.goto(fileUrl);
    await page.waitForSelector('#app');

    const counts = page.getByTestId('node-count');
    await expect(counts.first()).toBeVisible();

    const countText = await counts.first().innerText();
    expect(parseInt(countText.replace(/[^0-9]/g, ''), 10)).toBeGreaterThan(0);
  });

  test(`should show execution counts in the code gutter for ${report.name}`, async ({ page }) => {
    const fileUrl = `file://${report.path}`;
    await page.goto(fileUrl);
    await page.waitForSelector('#app');

    // Expand all folders
    const chevrons = page.getByTestId('tree-chevron').filter({ hasText: '▸' });
    while (await chevrons.count() > 0) {
      await chevrons.first().click();
      await page.waitForTimeout(100);
    }

    const hotFiles = page.getByTestId('tree-file').filter({ has: page.getByTestId('node-count') });
    const count = await hotFiles.count();
    
    let foundGutter = false;
    for (let i = 0; i < count; i++) {
      const file = hotFiles.nth(i);
      await file.click();
      await page.waitForTimeout(300);
      
      const gutterCounts = page.getByTestId('gutter-count');
      if (await gutterCounts.count() > 0) {
        foundGutter = true;
        break;
      }
    }
    expect(foundGutter).toBe(true);
  });
}

test('tree selection opens at the first executed line', { tag: '@fastLoop' }, async ({ page }) => {
  await page.addInitScript(() => localStorage.clear());
  await page.goto(`file://${emptyReport}`);
  await page.waitForSelector('#app');
  await page.getByTestId('all-files-toggle').click();

  await page.evaluate(() => {
    const content = Array.from({ length: 200 }, (_, index) => `line ${index + 1}`).join('\n');
    window.loadExecutionData?.({
      generatedAt: Date.now(),
      files: [
        {
          path: 'com/example/Hot.java',
          project: 'demo',
          content,
          counts: { '150': 7 },
          instrumentedLines: 1,
          coveredLines: 1,
          coveragePct: 1,
          instrumentedLineNumbers: [150]
        },
        {
          path: 'com/example/Cold.java',
          project: 'demo',
          content,
          counts: {},
          instrumentedLines: 1,
          coveredLines: 0,
          coveragePct: 0,
          instrumentedLineNumbers: [150]
        }
      ]
    });
  });

  await page.getByTestId('tree-file').filter({ hasText: 'Hot.java' }).click();
  await expect(page.locator('.code-line.is-target')).toHaveAttribute('data-line', '150');
  await expect.poll(() => page.locator('.code-scroller').evaluate(element => element.scrollTop))
    .toBeGreaterThan(0);

  await page.getByTestId('tree-file').filter({ hasText: 'Cold.java' }).click();
  await expect(page.locator('.code-line.is-target')).toHaveCount(0);
  await expect.poll(() => page.locator('.code-scroller').evaluate(element => element.scrollTop))
    .toBe(0);
});

test('file icons follow the top-level type the agent recorded', { tag: '@fastLoop' }, async ({ page }) => {
  await page.addInitScript(() => localStorage.clear());
  await page.goto(`file://${emptyReport}`);
  await page.waitForSelector('#app');
  await page.getByTestId('all-files-toggle').click();

  await page.evaluate(() => window.loadExecutionData?.({
    generatedAt: Date.now(),
    files: [
      { path: 'com/example/Shape.java', project: 'demo', content: 'interface Shape {}', counts: {}, classAccess: 0x0601 },
      { path: 'com/example/Circle.java', project: 'demo', content: 'class Circle {}', counts: {} }
    ]
  }));

  const icon = (name: string) =>
    page.getByTestId('tree-file').filter({ hasText: name }).locator('.icon svg text');
  await expect(icon('Shape.java')).toHaveText('I');
  await expect(icon('Circle.java')).toHaveText('C');
});

test('closing-brace counts are hidden until Braces is on, and the choice survives reload', async ({ page }) => {
  await page.goto(`file://${emptyReport}`);
  await page.evaluate(() => localStorage.clear());
  await page.reload();
  await page.waitForSelector('#app');
  const load = () => page.evaluate(() => window.loadExecutionData?.({
    generatedAt: Date.now(),
    files: [{
      path: 'com/example/Brace.java', project: 'demo',
      content: 'class Brace {\n  void run() {\n    work();\n  }\n}',
      counts: { '3': 5, '4': 4 }, instrumentedLines: 2, coveredLines: 2, coveragePct: 1,
      instrumentedLineNumbers: [3, 4]
    }]
  }));
  await load();
  await page.getByTestId('tree-file').filter({ hasText: 'Brace.java' }).click();
  const gutter = (line: number) => page.locator(`.code-line[data-line="${line}"] .code-gutter`);
  await expect(gutter(3).getByTestId('gutter-count')).toHaveText('5');
  await expect(gutter(4).getByTestId('gutter-count')).toHaveCount(0);
  await expect(gutter(4).getByTestId('gutter-brace-hidden')).toHaveCount(1);

  await page.getByTestId('brace-counts-toggle').click();
  await expect(gutter(4).getByTestId('gutter-count')).toHaveText('4');
  await page.reload();
  await page.waitForSelector('#app');
  await load();
  await page.getByTestId('tree-file').filter({ hasText: 'Brace.java' }).click();
  await expect(gutter(4).getByTestId('gutter-count')).toHaveText('4');
});

// The counts-only payload - what execution-report.json, the JSONP live feed and the deltas stream
// all carry - has content: null by design. Rendering from one must degrade to "no source to show"
// rather than throwing, which is what `--data=execution-report.json` regeneration produces.
test('renders a counts-only payload with no source content', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', (error) => errors.push(error.message));

  await page.goto(`file://${emptyReport}`);
  await page.waitForSelector('#app');

  await page.evaluate(() => {
    window.loadExecutionData?.({
      generatedAt: Date.now(),
      excludedPackages: [],
      files: [
        { path: 'com/example/NoSource.java', counts: { '3': 7 }, content: null, project: 'demo' }
      ]
    });
  });

  await expect(page.getByTestId('file-tree')).toBeVisible();
  expect(errors).toEqual([]);
});

test('formats billion-scale counts in the legend and file tree', async ({ page }) => {
  await page.goto(`file://${reports[0].path}`);
  await page.waitForSelector('#app');

  await page.evaluate(() => {
    window.loadExecutionData?.({
      generatedAt: Date.now() + 60_000,
      excludedPackages: [],
      files: [
        {
          path: 'com/example/Billion.java',
          project: 'demo',
          content: 'class Billion {}',
          counts: { '1': 1_338_116_526 }
        }
      ]
    });
  });

  await expect(page.getByTestId('legend-max-hits')).toHaveText('1.34B');
  await expect(page.getByTestId('tree-file').getByTestId('node-count')).toHaveText('1.34B');
});

test('aligns the gutter header and every row as the hit count grows', { tag: '@fastLoop' }, async ({ page }) => {
  await page.goto(`file://${emptyReport}`);
  await page.waitForSelector('#app');
  await page.waitForFunction(() => typeof window.loadExecutionData === 'function' && typeof window.REPORT_DATA !== 'string');

  const publish = (hits: number) => page.evaluate(hits => {
    window.loadExecutionData?.({
      generatedAt: Date.now() + 60_000,
      excludedPackages: [],
      files: [
        {
          path: 'com/example/WideCount.java',
          project: 'demo',
          content: ['class WideCount {', ' '.repeat(200) + 'int field;', ...Array(50).fill(''), '}'].join('\n'),
          counts: { '1': hits, '2': 95 }
        }
      ]
    });
  }, hits);

  await publish(10);
  await page.getByTestId('tree-file').filter({ hasText: 'WideCount.java' }).click();
  await page.evaluate(async () => { await document.fonts.ready; });
  const geometry = () => page.locator('.code-gutter').evaluateAll(gutters => gutters.slice(0, 4).map(gutter => ({
    gutter: gutter.getBoundingClientRect().width,
    line: gutter.children[0].getBoundingClientRect().right,
    hits: gutter.children[1].getBoundingClientRect().right
  })));
  const before = await geometry();

  await publish(1e18);
  await expect(page.getByTestId('gutter-count').first()).toHaveText('1000000000.00B');
  const widened = await geometry();
  expect(widened[0].gutter).toBeGreaterThan(before[0].gutter);
  expect(widened).toEqual(Array(4).fill(widened[0]));

  const header = page.getByTestId('gutter-columns');
  await expect(header).toHaveText(/Line\s*Hits/);
  const headerBounds = (await header.boundingBox())!;
  const treeBounds = (await page.getByTestId('tree-columns').boundingBox())!;
  expect(headerBounds.y).toBe(treeBounds.y);
  expect(headerBounds.height).toBe(treeBounds.height);

  const scroll = await page.locator('.code-scroller').evaluate(scroller => {
    scroller.scrollTo({ left: 200, top: 200, behavior: 'instant' });
    return { x: scroller.scrollLeft, y: scroller.scrollTop };
  });
  expect(scroll).toEqual({ x: 200, y: 200 });
  expect((await header.boundingBox())!.y).toBe(headerBounds.y);
  expect(await geometry()).toEqual(widened);
  await expect(page.locator('.code-line .code-gutter').first()).not.toHaveCSS('background-color', 'rgba(0, 0, 0, 0)');
});

test('renders only source projects from the supplied dependency graph', async ({ page }) => {
  await page.goto(`file://${reports[0].path}`);
  await page.waitForSelector('#app');

  await page.evaluate(() => {
    window.loadExecutionData?.({
      generatedAt: Date.now() + 60_000,
      projectGraph: {
        root: 'app',
        nodes: [
          { id: 'app', project: 'application', name: 'application', role: 'application' },
          { id: 'dependency', project: 'library', name: 'library', role: 'dependency' },
          { id: 'framework', project: 'micronaut-core', name: 'micronaut-core', role: 'dependency' }
        ],
        edges: [
          { from: 'app', to: 'dependency' },
          { from: 'app', to: 'framework' }
        ]
      },
      files: [
        { path: 'dep/Library.java', project: 'library-1.2.3', content: 'class Library {}', counts: { '1': 2 } },
        { path: 'app/Main.java', project: 'application', content: 'class Main {}', counts: { '1': 1 } }
      ]
    });
  });

  const projectNames = page.locator('.file-tree > .tree-node-wrapper > .tree-item [data-testid="node-name"]');
  await expect(projectNames).toHaveText(['application']);
  const libraryName = page.getByTestId('node-name').filter({ hasText: /^library-1\.2\.3$/ });
  await expect(libraryName).toBeVisible();
  const library = libraryName.locator('..');
  const dependencyFolder = page.getByTestId('node-name').filter({ hasText: /^dep$/ }).locator('..');
  const indent = await Promise.all([
    library.evaluate((element) => parseFloat((element as HTMLElement).style.paddingLeft)),
    dependencyFolder.evaluate((element) => parseFloat((element as HTMLElement).style.paddingLeft))
  ]);
  expect(indent[1]).toBeGreaterThan(indent[0]);
  await expect(page.getByTestId('node-name').filter({ hasText: /^micronaut-core$/ })).toHaveCount(0);
});

test('maps a versioned source archive to the longest artifact label', async ({ page }) => {
  await page.goto(`file://${reports[0].path}`);
  await page.waitForSelector('#app');

  await page.evaluate(() => {
    window.loadExecutionData?.({
      generatedAt: Date.now() + 60_000,
      projectGraph: {
        root: 'app',
        nodes: [
          { id: 'app', project: 'application', role: 'application' },
          { id: 'foo', project: 'foo', role: 'dependency' },
          { id: 'foo-bar', project: 'foo-bar', role: 'dependency' }
        ],
        edges: [{ from: 'app', to: 'foo-bar' }]
      },
      files: [
        { path: 'app/Main.java', project: 'application', content: 'class Main {}', counts: { '1': 1 } },
        { path: 'lib/Thing.java', project: 'foo-bar-1.0', content: 'class Thing {}', counts: { '1': 1 } }
      ]
    });
  });

  const topLevelProjects = page.locator(
    '.file-tree > .tree-node-wrapper > .tree-item [data-testid="node-name"]'
  );
  await expect(topLevelProjects).toHaveText(['application']);
  await expect(page.getByTestId('node-name').filter({ hasText: /^foo-bar-1\.0$/ })).toBeVisible();
});

// "Instrumented but never executed" and "never instrumented" are different claims and must look
// different. Only the former gets a marker; a brace or comment gets nothing.
test('marks instrumented lines that never executed, and only those', async ({ page }) => {
  await page.goto(`file://${emptyReport}`);
  await page.waitForSelector('#app');

  await page.evaluate(() => {
    window.loadExecutionData?.({
      generatedAt: Date.now(),
      excludedPackages: [],
      files: [
        {
          path: 'com/example/Zeroes.java',
          project: 'demo',
          content: 'line1\nline2\nline3\nline4',
          counts: { '1': 5 },
          instrumentedLines: 3,
          coveredLines: 1,
          coveragePct: 1 / 3,
          // 1 ran; 2 and 3 were instrumented and never ran; 4 was never instrumented.
          instrumentedLineNumbers: [1, 2, 3]
        }
      ]
    });
  });

  await page.getByTestId('tree-file').first().click();
  await expect(page.getByTestId('gutter-count').first()).toBeVisible();

  // Exactly the two instrumented-but-unexecuted lines are marked.
  await expect(page.getByTestId('gutter-never-run')).toHaveCount(2);
  await expect(page.getByTestId('gutter-never-run').first()).toHaveText('·');
});

// A class that loaded without counters may well have run: its lines must not read as never executed.
test('shows unmeasured lines apart from unexecuted ones, live and in the totals', async ({ page }) => {
  await page.goto(`file://${emptyReport}`);
  await page.waitForSelector('#app');

  await page.evaluate(() => {
    window.loadExecutionData?.({
      generatedAt: Date.now(),
      excludedPackages: [],
      files: [
        {
          path: 'com/example/Partly.java',
          project: 'demo',
          content: 'line1\nline2\nline3\nline4',
          counts: { '1': 5 },
          instrumentedLines: 2,
          coveredLines: 1,
          coveragePct: 0.5,
          instrumentedLineNumbers: [1, 2],
          unmeasuredLineNumbers: [3]
        },
        {
          path: 'com/example/Hidden.java',
          project: 'demo',
          content: 'line1',
          counts: {},
          instrumentedLines: 0,
          coveredLines: 0,
          instrumentedLineNumbers: [],
          unmeasuredLineNumbers: [1],
          unmeasuredReason: 'class loader demo.Loader cannot see the agent'
        }
      ],
      classLoads: { loaded: 3, measured: 2 }
    });
  });

  await expect(page.getByTestId('status-measured')).toHaveText('1 of 2 files measured');
  await expect(page.getByTestId('status-loads')).toHaveText('2 of 3 loaded classes measured');

  const partly = page.getByTestId('tree-file').filter({ hasText: 'Partly.java' });
  await expect(partly.getByTestId('node-coverage'))
    .toHaveAttribute('aria-label', '1/2 lines executed, 1 not measured');
  await partly.click();
  await expect(page.getByTestId('gutter-never-run')).toHaveCount(1);
  await expect(page.getByTestId('gutter-unmeasured')).toHaveCount(1);
  await expect(page.getByTestId('gutter-unmeasured')).toHaveText('—');

  await page.getByTestId('all-files-toggle').click();
  const hidden = page.getByTestId('tree-file').filter({ hasText: 'Hidden.java' });
  await expect(hidden.locator('.node-coverage'))
    .toHaveAttribute('title', 'Not measured: class loader demo.Loader cannot see the agent');
  await hidden.click();
  await expect(page.getByTestId('gutter-unmeasured')).toHaveCount(1);
  await expect(page.getByTestId('gutter-unmeasured'))
    .toHaveAttribute('title', 'Not measured: class loader demo.Loader cannot see the agent');
  await expect(page.getByTestId('gutter-never-run')).toHaveCount(0);
});

// A file ending in a newline has a trailing empty line, and it gets a row like any other. The
// alternative would be trimming the newline, which changes the file being reported on. Striping is
// the row's own background now, so a row and its stripe can no longer disagree by construction.
test('a trailing blank line still gets a row', async ({ page }) => {
  await page.goto(`file://${emptyReport}`);
  await page.waitForSelector('#app');

  await page.evaluate(() => {
    window.loadExecutionData?.({
      generatedAt: Date.now(),
      excludedPackages: [],
      files: [
        {
          path: 'com/example/TrailingNewline.java',
          project: 'demo',
          content: 'class A {\n  int x = 1;\n}\n\n',
          counts: { '2': 3 },
          instrumentedLines: 1,
          coveredLines: 1,
          coveragePct: 1
        }
      ]
    });
  });

  await page.getByTestId('tree-file').first().click();
  await expect(page.locator('.code-text').first()).toBeVisible();

  const { rows, gutters, striped } = await page.evaluate(() => ({
    rows: document.querySelectorAll('.code-line').length,
    gutters: document.querySelectorAll('.code-line .code-gutter').length,
    striped: document.querySelectorAll('.code-line.is-odd').length
  }));

  expect(rows).toBeGreaterThan(3);
  expect(gutters).toBe(rows);
  // Alternating rows, so every other one is striped and the count cannot drift from the rows.
  expect(striped).toBe(Math.floor(rows / 2));
});
