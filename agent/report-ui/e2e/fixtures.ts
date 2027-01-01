import path from 'path';

const projectRoot = path.resolve(process.cwd(), '../../');

/** Playwright captures the OS-assigned port from its own report server's startup output. */
export const reportUrl = (pathname: string) => {
  const port = process.env.HOTPATH_E2E_PORT;
  if (!port) throw new Error('The Playwright report server has not supplied its ephemeral port');
  return new URL(pathname, `http://127.0.0.1:${port}/`).href;
};

/** The report an integration-test module writes. */
export const reportFor = (module: string) =>
  path.join(projectRoot, module, 'target/site/jvm-hotpath/execution-report.html');

/**
 * Modules scripts/fastLoop.sh regenerated. Unset in the maven gate, where every module in the
 * reactor has just written its report; set, a spec must not read a report fastLoop left stale.
 */
const regenerated = process.env.E2E_FIXTURES?.split(',');

export const isRegenerated = (module: string) => !regenerated || regenerated.includes(module);

/** The Micronaut report with Nitrite sources: Micronaut 5 when fastLoop regenerated only that. */
export const micronautModule = isRegenerated('integration-tests-micronaut')
  ? 'integration-tests-micronaut'
  : 'integration-tests-micronaut-5';
