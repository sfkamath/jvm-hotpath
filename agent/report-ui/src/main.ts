import { createApp, ref, computed, nextTick, onMounted, onUnmounted, provide, shallowReactive, watch } from 'vue';
import Prism from 'prismjs';
import 'prismjs/components/prism-clike';
import 'prismjs/components/prism-java';
import prismDark from 'prismjs/themes/prism-okaidia.min.css?inline';
import prismLight from 'prismjs/themes/prism-coy.min.css?inline';
import { driver } from "driver.js";
import "driver.js/dist/driver.css";
import {
  buildTree, calculateCoverageColor, CLASS_ICONS, classIconsFor, calculateHeatmapColor, coverageSummary, diffCoverage,
  diffState, diffTotal, excludedPrefixes, FILE_FLASHES, fileNodePath, FLASH_FADE_MS, formatCount, isExcludedPath, POLL_INTERVAL,
  setHeatRampTheme, TreeNode, unmeasuredText,
  type FileData, type ProjectGraph
} from './tree';

interface ReportPayload {
  generatedAt: number;
  snapshotState?: 'LIVE' | 'FINAL' | 'UNRECONCILED';
  /** Highest delta sequence per contributing run already folded into these counts. */
  deltaWatermarks?: Record<string, number>;
  /** Final-boundary invariants that did not hold; the counts are still complete. */
  unreconciled?: string[];
  /** In-scope classes loaded, and how many of them got line counters. */
  classLoads?: { loaded: number; measured: number };
  files: FileData[];
  excludedPackages?: string[];
  projectGraph?: ProjectGraph;
}

/** Sequenced increments emitted by the live report server. */
interface DeltaSection {
  kind: 'delta';
  schemaVersion: number;
  runId: string;
  sequence: number;
  generatedAt: number;
  reset: boolean;
  files?: FileData[];
}

declare global {
  interface Window {
    REPORT_DATA?: string | ReportPayload | FileData[];
    REPORT_GENERATED_AT?: number;
    REPORT_JSON?: string;
    REPORT_JSONP?: string;
    /** Loopback origin of the writing JVM's server, empty when it started no server. */
    REPORT_SERVER?: string;
    loadExecutionData?: (data?: unknown, generatedAt?: number) => void;
  }
}

const normalizePayload = (payload: ReportPayload | FileData[] | undefined): ReportPayload => {
  if (!payload) {
    return { generatedAt: 0, files: [] };
  }
  if (Array.isArray(payload)) {
    return { generatedAt: 0, files: payload };
  }
  if (Array.isArray(payload.files)) {
    return {
      generatedAt: payload.generatedAt || 0,
      snapshotState: payload.snapshotState || 'LIVE',
      files: payload.files,
      excludedPackages: payload.excludedPackages || [],
      projectGraph: payload.projectGraph,
      deltaWatermarks: payload.deltaWatermarks,
      unreconciled: payload.unreconciled,
      classLoads: payload.classLoads
    };
  }
  return { generatedAt: 0, files: [] };
};

const initialPayload = normalizePayload(typeof window.REPORT_DATA === 'string' ? undefined : window.REPORT_DATA);
excludedPrefixes.value = initialPayload.excludedPackages || [];
const jsonFile = window.REPORT_JSON || 'execution-report.json';
const jsonpFile = window.REPORT_JSONP || 'execution-report.js';
const serverOrigin = (window.REPORT_SERVER || '').replace(/\/$/, '');
const OFFLINE_TIMEOUT = Math.max(6000, POLL_INTERVAL * 3);
const pageLoadedAt = Date.now();
let lastUpdate =
  Math.max(initialPayload.generatedAt, window.REPORT_GENERATED_AT || 0, pageLoadedAt);
let lastReceivedAt = pageLoadedAt;

const formatBigCount = (count: number) => new Intl.NumberFormat().format(count);

const highlightJava = (source: string) =>
  Prism.highlight(source, Prism.languages.java, 'java');

// A coverage cell has three states, and they must not read alike: a percentage, 'x' for a package
// the build excluded from instrumentation, and '-' for one that was never inventoried - unknown,
// which is not the same claim as unused.
const formatCoverage = (coveragePct?: number, excluded?: boolean) => {
  if (excluded) return 'x';
  if (coveragePct === undefined || coveragePct === null || !isFinite(coveragePct)) return '-';
  return Math.round(coveragePct * 100) + '%';
};

// Bumped on every accepted live payload, so the status bar can distinguish a live connection that
// is delivering data from one that is merely open.
const refreshCount = ref(0);
const lastUpdateAt = ref(0);

// When the data itself was produced, as opposed to when this page last received it. A report
// opened from a build directory days later is otherwise indistinguishable from a fresh one.
const reportGeneratedAt = ref(
  initialPayload.generatedAt || window.REPORT_GENERATED_AT || 0
);
// window.REPORT_DATA is a gzip string for any real report; its actual snapshotState only becomes
// known once onMounted decompresses it, asynchronously, after this module's top-level code (and
// the first updateLiveStatus tick) already ran. Defaulting the gap to 'LIVE' let a report that is
// really FINAL claim Live for that first instant - default to the conservative reading instead.
const snapshotState = ref<'LIVE' | 'FINAL' | 'UNRECONCILED'>(
  initialPayload.snapshotState || (typeof window.REPORT_DATA === 'string' ? 'FINAL' : 'LIVE')
);
    const unreconciled = ref<string[]>(initialPayload.unreconciled || []);
    const classLoads = ref(initialPayload.classLoads);

// Both themes are bundled, so a report opened offline still highlights its source.
const setPrismTheme = (dark: boolean) => {
  const style = document.getElementById('prism-css');
  if (!style) return;
  style.textContent = dark ? prismDark : prismLight;
};

const getStoredThemeSafe = () => {
  try {
    return localStorage.getItem('theme');
  } catch (e) {
    return null;
  }
};

const initTheme = () => {
  document.documentElement.style.setProperty('--flash-duration', `${FLASH_FADE_MS}ms`);
  const saved = getStoredThemeSafe();
  const body = document.body;
  if (saved === 'light') {
    body.classList.add('light-mode');
    setPrismTheme(false);
    setHeatRampTheme(false);
  } else {
    body.classList.remove('light-mode');
    setPrismTheme(true);
    setHeatRampTheme(true);
  }
};

/**
 * Splits highlighted HTML into one string per source line, keeping every span balanced.
 *
 * <p>A token can span lines - a block comment, a text block - so a plain split on the newline would
 * leave an opening span on one line and its close on another, and the browser would repair that by
 * swallowing the rest of the file into the comment. Each line therefore closes whatever is open and
 * the next line reopens it. Prism emits only span elements and escapes markup in the source, so
 * scanning for angle brackets is enough; there are no void or attribute-quoted edge cases here.
 */
const splitHighlighted = (html: string): string[] => {
  const lines: string[] = [];
  const open: string[] = [];
  let current = '';
  let index = 0;
  while (index < html.length) {
    const character = html[index];
    if (character === '<') {
      const end = html.indexOf('>', index);
      if (end < 0) {
        current += html.slice(index);
        break;
      }
      const tag = html.slice(index, end + 1);
      current += tag;
      if (tag.startsWith('</')) open.pop();
      else if (!tag.endsWith('/>')) open.push(tag);
      index = end + 1;
    } else if (character === '\n') {
      lines.push(current + open.map(() => '</span>').join(''));
      current = open.join('');
      index += 1;
    } else {
      const nextTag = html.indexOf('<', index);
      const nextBreak = html.indexOf('\n', index);
      const stops = [nextTag, nextBreak].filter(stop => stop >= 0);
      const stop = stops.length ? Math.min(...stops) : html.length;
      current += html.slice(index, stop);
      index = stop;
    }
  }
  lines.push(current);
  return lines;
};

const root = document.getElementById('app');
const appTemplate = root ? root.innerHTML : '';

createApp({
  components: { TreeNode },
  template: appTemplate,
  setup() {
    const rawData = ref<FileData[]>(initialPayload.files);
    const fileFlashes = shallowReactive(new Map<string, ReturnType<typeof setTimeout>>());
    provide(FILE_FLASHES, fileFlashes);
    const fileTotal = (file: FileData) => Object.values(file.counts).reduce((sum, count) => sum + count, 0);
    watch(rawData, (files, previous) => {
      if (!previous.length) return;
      // Track the full snapshots so a file hidden by diff mode can flash as soon as it gains hits.
      const previousTotals = new Map(previous.map(file => [fileNodePath(file), fileTotal(file)]));
      for (const file of files) {
        const path = fileNodePath(file);
        if (fileTotal(file) <= (previousTotals.get(path) ?? 0)) continue;
        clearTimeout(fileFlashes.get(path));
        fileFlashes.set(path, setTimeout(() => fileFlashes.delete(path), FLASH_FADE_MS));
      }
    }, { flush: 'sync' });
    onUnmounted(() => fileFlashes.forEach(timeout => clearTimeout(timeout)));
    provide(CLASS_ICONS, computed(() => classIconsFor(rawData.value
      .filter((file) => file.classAccess != null)
      .map((file) => ({ className: file.path.replace(/\.java$/, ''), classAccess: file.classAccess })))));
    const projectGraph = ref<ProjectGraph | undefined>(initialPayload.projectGraph);
    const getShowAll = () => {
      try {
        return localStorage.getItem('showAllSources') === 'true';
      } catch (e) {
        return false;
      }
    };
    const showAll = ref(getShowAll());
    const getShowAggregates = () => {
      try {
        const value = localStorage.getItem('showAggregates');
        return value === null ? true : value === 'true';
      } catch (e) {
        return true;
      }
    };
    const showAggregates = ref(getShowAggregates());
    const getShowBraceCounts = () => {
      try {
        return localStorage.getItem('showBraceCounts') === 'true';
      } catch (e) {
        return false;
      }
    };
    const showBraceCounts = ref(getShowBraceCounts());

    const toggleDiffMode = () => {
      // Reset the baseline for the whole report, including files hidden during the current lap.
      diffState.baseline.value = new Map(rawData.value.map(file => [fileNodePath(file), { ...file.counts }]));
      diffState.startedAt.value = Date.now();
      diffState.active.value = true;
    };

    const stopDiffMode = () => {
      diffState.active.value = false;
      diffState.baseline.value = new Map();
      diffState.startedAt.value = 0;
    };

    const filteredFiles = computed(() => {
      if (showAll.value) return rawData.value;
      if (diffState.active.value) {
        const baselines = diffState.baseline.value;
        return rawData.value.filter(file => {
          const baseline = baselines.get(fileNodePath(file));
          return Object.entries(file.counts).some(([line, count]) => count > (baseline?.[line] || 0));
        });
      }
      return rawData.value.filter((f) => Object.values(f.counts).some((c) => c > 0));
    });
    const fileTree = computed(() => buildTree(filteredFiles.value, projectGraph.value));
    const selectedFile = ref<TreeNode | null>(null);
    const highlightedCode = ref('');
    // One element per source line, each carrying its own gutter. The file is still
    // highlighted as a whole and then split: highlighting each line on its own would restart
    // Prism's state at every newline, and a javadoc block would stop looking like one after its
    // first line.
    const highlightedLines = ref<string[]>([]);
    const getStoredTheme = () => {
      try {
        return localStorage.getItem('theme') || 'dark';
      } catch (e) {
        return 'dark';
      }
    };

    const initialTheme = getStoredTheme();
    const isDarkMode = ref(initialTheme === 'dark');
    const isLive = ref(false);
    const liveError = ref<string | null>(null);
    // 'LIVE' is the only snapshotState an agent still writing to this page can produce; FINAL and
    // UNRECONCILED both mean instrumentation has stopped and this is the last write it will ever
    // make. That page will never change again, so no amount of successfully re-reading its frozen
    // snapshot makes it live - every writer of isLive must defer to this, or a disk copy vs. an
    // idle-but-alive sidecar (indistinguishable by polling behaviour alone) disagree every couple
    // of seconds and the dot blinks.
    const canBeLive = () => snapshotState.value === 'LIVE';

    // One guided pass over the redesigned surfaces. The steps are filtered against the live DOM
    // because some of them - diff mode, live status - exist only when the report carries the data
    // behind them, and driver.js would otherwise stop on an element that is not there. The final step hands the reader back to the reference sheet.
    const startTour = () => {
      const performTour = () => {
        // Give Vue and Prism a moment to settle the DOM
        nextTick(() => {
          setTimeout(() => {
            const pickRandom = <T,>(items: T[]) =>
              items[Math.floor(Math.random() * items.length)];
            const pickCountElement = (selector: string) => {
              const elements = Array.from(document.querySelectorAll(selector)).filter(
                (el) => (el.textContent || '').trim().length > 0
              );
              return elements.length ? pickRandom(elements) : null;
            };

            const treeCount = pickCountElement('.node-count');
            const gutterCount = pickCountElement('[data-testid="gutter-count"]');

            const steps = [
              {
                element: treeCount || '.sidebar-header',
                popover: {
                  title: 'The Hotpath X-Ray',
                  description: 'This is the core of JVM Hotpath: <b>Frequency</b>. The file tree aggregates counts across your entire project, highlighting where the most execution is happening.'
                }
              },
              {
                element: gutterCount || '.gutter',
                popover: {
                  title: 'Line-Level Intensity',
                  description: 'In the gutter, you see exactly how many times each specific line executed. A hot line is a bright numeral; an amber <b>·</b> marks a line that was instrumented and never ran, which is a different statement from a line that was never measured at all.'
                }
              },
              {
                element: '[data-testid="live-status"]',
                popover: {
                  title: 'Live Updates',
                  description: 'The pulse indicates if the report is receiving live data. Watch these counts increase in real-time as your application runs.'
                }
              },
              {
                element: '[data-testid="diff-mode-group"]',
                popover: {
                  title: 'Diff Mode',
                  description: 'Click Diff Mode to re-zero counts. This allows you to isolate the execution impact of a specific action, perfect for catching regressions during refactoring.'
                }
              },
              {
                element: '.heatmap-legend',
                popover: {
                  title: 'Global Heatmap',
                  description: 'Colour does exactly one job in this report: execution frequency. The scale runs from one execution to the project-wide maximum, and nothing else - not even coverage - is allowed onto it.'
                }
              },
              {
                element: '[data-testid="how-to-read-toggle"]',
                popover: {
                  title: 'How To Read This',
                  description: 'The measurement boundaries live here: why never-executed is not dead code, and what each mark means. Re-open this tour from the same sheet.'
                }
              }
            ];

            const present = steps.filter(step =>
              typeof step.element !== 'string' || !!document.querySelector(step.element)
            );

            driver({ showProgress: true, steps: present }).drive();
          }, 150); // Small buffer for rendering
        });
      };

      // Proactively select a "hot" file if nothing is selected or if the current one is empty
      const findHotFile = (nodes: TreeNode[]): TreeNode | null => {
        for (const node of nodes) {
          if (!node.children && node.totalCount > 0) return node;
          if (node.children) {
            const found = findHotFile(node.children);
            if (found) return found;
          }
        }
        return null;
      };

      if (!selectedFile.value || selectedFile.value.totalCount === 0) {
        const hotFile = findHotFile(fileTree.value);
        if (hotFile) {
          selectFile(hotFile);
        }
      }

      performTour();
    };

    const getSidebarWidth = () => {
      try {
        return parseInt(localStorage.getItem('sidebarWidth') || '300');
      } catch (e) {
        return 300;
      }
    };
    const sidebarWidth = ref(getSidebarWidth());
    const isResizing = ref(false);
    const treeContainer = ref<HTMLElement | null>(null);

    const startResizing = () => {
      isResizing.value = true;
      document.addEventListener('mousemove', handleResizing);
      document.addEventListener('mouseup', stopResizing);
      document.body.style.cursor = 'col-resize';
      document.body.style.userSelect = 'none';
    };

    const handleResizing = (e: MouseEvent) => {
      if (!isResizing.value) return;
      const newWidth = Math.max(200, Math.min(800, e.clientX));
      sidebarWidth.value = newWidth;
    };

    const stopResizing = () => {
      isResizing.value = false;
      localStorage.setItem('sidebarWidth', sidebarWidth.value.toString());
      document.removeEventListener('mousemove', handleResizing);
      document.removeEventListener('mouseup', stopResizing);
      document.body.style.cursor = '';
      document.body.style.userSelect = '';
    };
    // The heatmap colours individual lines, so its range is the hottest single line - not the
    // hottest file. Normalising line counts against a file's cumulative total compressed every
    // line into the cool end of the scale: a file totalling 56M made a 7.9M line look tepid.
    const globalMax = computed(() => {
      let max = 1;
      const traverse = (nodes: TreeNode[]) => {
        nodes.forEach(node => {
          if (!node.children) { // Only files hold line counts
            const baseline = diffState.baseline.value.get(node.path);
            Object.entries(node.counts || {}).forEach(([line, count]) => {
              const current = Number(count) || 0;
              const previous = baseline ? Number(baseline[line]) || 0 : 0;
              const value = diffState.active.value ? Math.max(0, current - previous) : current;
              if (value > max) max = value;
            });
          } else {
            traverse(node.children);
          }
        });
      };
      traverse(fileTree.value);
      return max;
    });
    const totalFiles = computed(() => filteredFiles.value.length);
    const totalExecutions = computed(() => fileTree.value.reduce(
      (sum, node) => sum + (diffState.active.value ? diffTotal(node) : node.totalCount), 0
    ));

    initTheme();

    const toggleTheme = () => {
      isDarkMode.value = !isDarkMode.value;
      document.body.classList.toggle('light-mode', !isDarkMode.value);
      try {
        localStorage.setItem('theme', isDarkMode.value ? 'dark' : 'light');
      } catch (e) {
        // Ignore storage errors
      }
      setPrismTheme(isDarkMode.value);
      setHeatRampTheme(isDarkMode.value);
    };

    const toggleShowAll = () => {
      showAll.value = !showAll.value;
      try {
        localStorage.setItem('showAllSources', showAll.value.toString());
      } catch (e) {
        // Ignore storage errors
      }
    };

    const toggleShowAggregates = () => {
      showAggregates.value = !showAggregates.value;
      try {
        localStorage.setItem('showAggregates', showAggregates.value.toString());
      } catch (e) {
        // Ignore storage errors
      }
    };

    const toggleShowBraceCounts = () => {
      showBraceCounts.value = !showBraceCounts.value;
      try {
        localStorage.setItem('showBraceCounts', showBraceCounts.value.toString());
      } catch (e) {
        // Ignore storage errors
      }
    };

    /** Tree selection is a fresh starting point, opened at the first line this run executed. */
    const selectFileFromTree = (node: TreeNode) => {
      selectFile(node);
      const firstExecutedLine = Object.keys(node.counts || {})
        .map(Number)
        .filter(line => Number.isInteger(line) && line > 0 && getExecutionCount(line) > 0)
        .sort((a, b) => a - b)[0];
      targetLine.value = firstExecutedLine ?? null;
      scrollToLine(firstExecutedLine ?? 1);
    };

    const updateLocationHash = (path: string, line?: number) => {
      const suffix = line === undefined ? '' : `:${line}`;
      window.history.replaceState(null, '', '#' + encodeURIComponent(path) + suffix);
    };

    const selectFile = (node: TreeNode) => {
      if (selectedFile.value === node) return;
      selectedFile.value = node;
      if (node && node.path) updateLocationHash(node.path);
      nextTick(() => {
        highlightCode();
      });
    };

    const highlightCode = () => {
      if (!selectedFile.value) return;
      const raw = selectedFile.value.lines.join('\n');
      highlightedCode.value = highlightJava(raw);
      highlightedLines.value = splitHighlighted(highlightedCode.value);
    };

    const updateLiveStatus = () => {
      if (!canBeLive()) {
        isLive.value = false;
        liveError.value = 'Offline';
        return;
      }
      if (!lastReceivedAt) {
        isLive.value = false;
        liveError.value = 'Offline';
        return;
      }
      const age = Date.now() - lastReceivedAt;
      if (age > OFFLINE_TIMEOUT) {
        isLive.value = false;
        liveError.value = 'Stale';
      } else {
        isLive.value = true;
        liveError.value = null;
      }
    };

    // What each contributing run has already been folded in up to. A snapshot is authoritative,
    // so every load overwrites these; a delta at or below its run's mark is already contained here
    // and must be skipped rather than added a second time.
    const deltaSequences = new Map<string, number>();

    const loadExecutionData = (newData?: unknown, generatedAt?: number) => {
      if (!newData) return;
      const payload = normalizePayload(newData as ReportPayload);
      const incomingAt = generatedAt || payload.generatedAt || 0;
      
      // Delta sequences order snapshots of one report; timestamps, which come from the clocks of
      // whichever JVMs wrote them, only decide between equal sequences or reports without any.
      const watermarks = new Map(Object.entries(payload.deltaWatermarks || {})
        .map(([run, sequence]) => [run, Number(sequence) || 0] as const));
      // A snapshot sharing no run with this one is a new report, as when a non-append run starts.
      const sameReport = Array.from(watermarks.keys()).some(run => deltaSequences.has(run));
      // An append report only gains runs, so one it lacks counts as behind.
      if (sameReport && Array.from(deltaSequences)
          .some(([run, held]) => (watermarks.get(run) ?? -1) < held)) return;
      const advances = sameReport && Array.from(watermarks)
        .some(([run, sequence]) => sequence > (deltaSequences.get(run) ?? -1));

      // Allow update if it's the first real data, or if it's newer
      const isInitial = lastUpdate === pageLoadedAt || lastUpdate === 0;
      if (!advances && !isInitial && incomingAt > 0 && incomingAt <= lastUpdate) return;

      // Only a snapshot that is actually applied moves the marks.
      if (watermarks.size) {
        deltaSequences.clear();
        watermarks.forEach((sequence, run) => deltaSequences.set(run, sequence));
      }

      if (payload.excludedPackages) excludedPrefixes.value = payload.excludedPackages;
      if (payload.projectGraph) projectGraph.value = payload.projectGraph;
      snapshotState.value = payload.snapshotState || 'LIVE';
      unreconciled.value = payload.unreconciled || [];
      classLoads.value = payload.classLoads;
      
      const scrollPos = treeContainer.value?.scrollTop || 0;
      
      const countsOnly =
        payload.files.length > 0 && payload.files.every((file) => file.content == null);
      if (rawData.value.length > 0 && countsOnly) {
         const newFilesMap = new Map(
             payload.files.map((f) => [`${(f.project || 'unknown').trim() || 'unknown'}::${f.path}`, f])
         );
         rawData.value = rawData.value.map(file => {
             const key = `${(file.project || 'unknown').trim() || 'unknown'}::${file.path}`;
             const updated = newFilesMap.get(key);
             return updated ? { ...file, ...updated, content: file.content } : file;
         });
      } else {
         rawData.value = payload.files;
      }
      
      if (canBeLive()) {
        isLive.value = true;
        liveError.value = null;
      }
      lastUpdate = incomingAt || Date.now();
      lastReceivedAt = Date.now();
      lastUpdateAt.value = lastReceivedAt;
      refreshCount.value += 1;
      if (incomingAt) reportGeneratedAt.value = incomingAt;

      nextTick(() => {
        if (selectedFile.value?.path) {
          const refreshed = findNodeByPath(selectedFile.value.path, fileTree.value);
          if (refreshed && refreshed !== selectedFile.value) {
            selectedFile.value = refreshed;
            highlightCode();
          }
        }
        if (treeContainer.value) {
          treeContainer.value.scrollTop = scrollPos;
        }
      });
    };

    window.loadExecutionData = loadExecutionData;

    const tryJSONP = (cacheBust = true) =>
      new Promise<boolean>((resolve) => {
        const oldScript = document.getElementById('jsonp-data');
        if (oldScript) oldScript.remove();
        const script = document.createElement('script');
        script.id = 'jsonp-data';
        const isLocal = window.location.protocol === 'file:';
        const useBust = cacheBust || isLocal;
        const url = jsonpFile + (useBust ? '?t=' + Date.now() : '');
        let resolved = false;
        const finish = (ok: boolean) => {
          if (resolved) return;
          resolved = true;
          resolve(ok);
        };
        script.onload = () => finish(true);
        script.onerror = () => finish(false);
        setTimeout(() => finish(false), 1500);
        script.src = url;
        document.head.appendChild(script);
      });

    const tryFetch = async () => {
      try {
        const res = await fetch(jsonFile + '?t=' + Date.now());
        if (!res.ok) throw new Error('fetch failed');
        const data = await res.json();
        loadExecutionData(data);
        return true;
      } catch (error) {
        if (!sseConnected.value) {
          isLive.value = false;
          liveError.value = 'Offline';
        }
        return false;
      }
    };

    // A page opened from disk cannot fetch its sidecar; only the script tag can reload it.
    const resync = () => (window.location.protocol === 'file:' ? tryJSONP() : tryFetch());

    const applyDelta = async (delta: DeltaSection) => {
      if (delta.schemaVersion !== 2 || delta.reset) {
        await resync();
        return;
      }
      // Runs are admitted by watermark, not by identity. In append mode every fork writes its own
      // sequence to the shared stream, so rejecting a foreign runId would refetch the whole
      // snapshot on every delta and never apply one.
      const previous = deltaSequences.get(delta.runId);
      if (previous === undefined) {
        // No mark for this run: the snapshot cannot say whether it already contains this
        // increment. A reload establishes the mark, and the run's next delta applies normally.
        await resync();
        return;
      }
      if (delta.sequence <= previous) return;
      if (delta.sequence !== previous + 1) {
        await resync();
        return;
      }
      deltaSequences.set(delta.runId, delta.sequence);

      snapshotState.value = 'LIVE';
      if (delta.files?.length) {
        const files = new Map(rawData.value.map(file => [
          `${file.project || 'unknown'}::${file.path}`, { ...file, counts: { ...file.counts } }
        ]));
        delta.files.forEach(increment => {
          const key = `${increment.project || 'unknown'}::${increment.path}`;
          const file = files.get(key) || { ...increment, counts: {} };
          Object.entries(increment.counts || {}).forEach(([line, count]) => {
            file.counts[line] = (Number(file.counts[line]) || 0) + (Number(count) || 0);
          });
          // Same rule as FileData.measure: a hit proves a line was measured somewhere.
          const ran = (line: number) => (Number(file.counts[String(line)]) || 0) > 0;
          const uncounted = [...(file.unmeasuredLineNumbers || []), ...(increment.unmeasuredLineNumbers || [])];
          const unknown = new Set(uncounted.filter(line => !ran(line)));
          const measured = [...new Set([
            ...(file.instrumentedLineNumbers || []), ...(increment.instrumentedLineNumbers || [])
          ])].filter(line => !unknown.has(line));
          if (measured.length || unknown.size) {
            file.instrumentedLineNumbers = measured;
            file.unmeasuredLineNumbers = [...unknown];
            file.unmeasuredReason =
              unknown.size ? file.unmeasuredReason || increment.unmeasuredReason : undefined;
            file.coveredLines = measured.filter(ran).length;
            file.instrumentedLines = measured.length;
            file.coveragePct = measured.length ? file.coveredLines / measured.length : undefined;
          }
          files.set(key, file);
        });
        rawData.value = Array.from(files.values());
      }
      await nextTick();
      if (selectedFile.value?.path) {
        const refreshed = findNodeByPath(selectedFile.value.path, fileTree.value);
        if (refreshed && refreshed !== selectedFile.value) {
          selectedFile.value = refreshed;
          highlightCode();
        }
      }
      // A delta published on another run's behalf can be older than what is already shown.
      lastUpdate = Math.max(lastUpdate, delta.generatedAt || Date.now());
      lastUpdateAt.value = lastUpdate;
      reportGeneratedAt.value = delta.generatedAt || reportGeneratedAt.value;
      refreshCount.value += 1;
      isLive.value = true;
      liveError.value = null;
    };

    const isPolling = ref(false);
    let eventSource: EventSource | null = null;
    const sseConnected = ref(false);

    // Polls even while the stream is connected. The stream only makes updates arrive sooner: it
    // carries this JVM's deltas, so it says nothing about other runs appending to the same report,
    // and a delta can be journalled without ever being sent.
    const pollData = async () => {
      if (isPolling.value) return;
      isPolling.value = true;
      const beforeUpdate = lastUpdate;
      let success = await tryJSONP(true);
      if (success && lastUpdate > beforeUpdate) {
        // Updated via JSONP
      } else if (window.location.protocol === 'file:') {
        success = await tryJSONP(false);
      }
      if (!success && window.location.protocol !== 'file:') {
        success = await tryFetch();
      }
      isPolling.value = false;
      if (success && canBeLive()) {
        // A sidecar can legitimately keep the same generatedAt while it is being polled. Its
        // successful delivery is still a heartbeat and must keep the connection live.
        lastReceivedAt = Date.now();
        lastUpdateAt.value = lastReceivedAt;
        isLive.value = true;
        liveError.value = null;
      } else if (success) {
        isLive.value = false;
        liveError.value = 'Offline';
      } else if (canBeLive() && !sseConnected.value) {
        isLive.value = false;
        liveError.value = 'Offline';
      }
    };

    const pollInterval = setInterval(pollData, POLL_INTERVAL);
    const statusInterval = setInterval(updateLiveStatus, 1000);
    updateLiveStatus();

    onUnmounted(() => {
      clearInterval(pollInterval);
      clearInterval(statusInterval);
      eventSource?.close();
    });

    const findNodeByPath = (path: string, nodes: TreeNode[]): TreeNode | null => {
      for (const node of nodes) {
        if (node.path === path) return node;
        if (node.children) {
          const found = findNodeByPath(path, node.children);
          if (found) return found;
        }
      }
      return null;
    };

    onMounted(async () => {
      let embeddedHasCounts = false;
      if (typeof window.REPORT_DATA === 'string') {
        try {
          const res = await fetch('data:application/octet-stream;base64,' + window.REPORT_DATA);
          const ds = new DecompressionStream('gzip');
          const decompressed = new Response(res.body!.pipeThrough(ds));
          const parsed = await decompressed.json();
          const payload = normalizePayload(parsed);
          if (payload.excludedPackages) excludedPrefixes.value = payload.excludedPackages;
          if (payload.projectGraph) projectGraph.value = payload.projectGraph;
          snapshotState.value = payload.snapshotState || 'LIVE';
          unreconciled.value = payload.unreconciled || [];
          classLoads.value = payload.classLoads;
          rawData.value = payload.files;
          Object.entries(payload.deltaWatermarks || {}).forEach(([run, sequence]) => {
            deltaSequences.set(run, Number(sequence) || 0);
          });
          embeddedHasCounts = payload.files.some((file) =>
            Object.values(file.counts || {}).some((count) => count > 0)
          );
          lastUpdate = Math.max(payload.generatedAt || 0, window.REPORT_GENERATED_AT || 0, pageLoadedAt);
          window.REPORT_DATA = payload;
        } catch (e) {
          console.error("Failed to decompress REPORT_DATA", e);
        }
      }

      // A report with a zero-count embedded snapshot is stale until its sidecar arrives. Refresh
      // that case immediately; reports carrying counts should not race a caller's live update.
      if (!embeddedHasCounts) await pollData();

      const hash = window.location.hash.substring(1);
      if (hash) {
        const decodedHash = decodeURIComponent(hash);
        const locationMatch = decodedHash.match(/^(.*):([1-9]\d*)$/);
        const path = locationMatch ? locationMatch[1] : decodedHash;
        const line = locationMatch ? Number(locationMatch[2]) : null;
        const target = findNodeByPath(path, fileTree.value);
        if (target) {
          selectFile(target);
          if (line !== null) {
            // Selecting the file records its path; keep the line from the incoming deep link.
            updateLocationHash(target.path, line);
            targetLine.value = line;
            scrollToLine(line);
          }
        }
      }

      // The report is usually opened from disk, so the stream is addressed at the origin the agent
      // wrote into the page. A relative URL only works in the one case where something else happens
      // to be serving the report directory, and then it is the wrong server.
      const streamOrigin =
        serverOrigin ||
        (window.location.protocol === 'http:' || window.location.protocol === 'https:' ? '' : null);
      if (streamOrigin !== null) {
        eventSource = new EventSource(streamOrigin + '/stream');
        eventSource.onopen = () => {
          sseConnected.value = true;
          isLive.value = true;
          liveError.value = null;
        };
        eventSource.onmessage = event => {
          lastReceivedAt = Date.now();
          lastUpdateAt.value = lastReceivedAt;
          try {
            const message = JSON.parse(event.data) as DeltaSection;
            if (message.kind === 'delta') void applyDelta(message);
          } catch (error) {
            void resync();
          }
        };
        eventSource.onerror = () => {
          sseConnected.value = false;
          isLive.value = false;
          liveError.value = 'Reconnecting';
        };
      }
    });

    const getExecutionCount = (lineNum: number) => {
      if (!selectedFile.value) return 0;
      const current = Number(selectedFile.value.counts?.[lineNum.toString()] || 0);
      if (!diffState.active.value) return current;
      
      const baseline = diffState.baseline.value.get(selectedFile.value.path)?.[lineNum.toString()] || 0;
      return Math.max(0, current - baseline);
    };

    // The code-pane header reads the same three states as the tree cell - a percentage, 'x' for an
    // excluded package, '-' for one never inventoried - and re-zeroes in diff mode, so the two
    // places a file's coverage appears cannot disagree.
    const selectedFileExcluded = computed(() =>
      !!selectedFile.value &&
      isExcludedPath(selectedFile.value.filePath || selectedFile.value.path)
    );

    const selectedFileCoveragePct = computed(() => {
      if (!selectedFile.value) return undefined;
      if (!diffState.active.value) return selectedFile.value.coveragePct;
      const { instrumented, covered } = diffCoverage(selectedFile.value);
      return instrumented ? covered / instrumented : undefined;
    });

    const selectedFileCoverageColor = computed(() =>
      calculateCoverageColor(selectedFileCoveragePct.value, selectedFileExcluded.value)
    );

    const showSelectedFileCoverage = computed(
      () => selectedFileExcluded.value || selectedFileCoveragePct.value !== undefined
    );

    const selectedFileCoverageTitle = computed(() => {
      if (!selectedFile.value) return '';
      if (selectedFileExcluded.value) {
        return 'Excluded from instrumentation by the profiled build';
      }
      if (diffState.active.value) {
        const { instrumented, covered } = diffCoverage(selectedFile.value);
        if (!instrumented) return 'No instrumented-line inventory for this file';
        return `${covered}/${instrumented} lines executed since reset`;
      }
      return coverageSummary(selectedFile.value);
    });

    // Lines the agent inventoried for the selected file. A line in here with no executions was
    // measured and never ran; a line absent from it - a brace, a comment - was never instrumented,
    // and claiming "never executed" for those would be false.
    const instrumentedLineSet = computed(
      () => new Set(selectedFile.value?.instrumentedLineNumbers || [])
    );

    const isNeverExecuted = (lineNum: number) =>
      instrumentedLineSet.value.has(lineNum) && getExecutionCount(lineNum) === 0;

    const unmeasuredLineSet = computed(
      () => new Set(selectedFile.value?.unmeasuredLineNumbers || [])
    );

    // javac puts a void method's implicit return on its closing brace, so that line repeats the
    // method's entries less its exceptional exits. The probe and count stay recorded - a shortfall
    // shows an exception path was taken - but by default the gutter does not repeat the number.
    const isCountHidden = (lineNum: number) =>
      !showBraceCounts.value && /^\s*}\s*$/.test(selectedFile.value?.lines[lineNum - 1] || '');

    // --- status bar -------------------------------------------------------------------------
    // Deliberately computed from rawData, the whole payload, not from filteredFiles: the headline
    // must not move when the "All files" toggle changes what is displayed. It is also the absolute
    // figure for the run, unaffected by diff mode - the diff lens is reported separately, because
    // "how much of this library do we use" is a property of the run, not of the current lap.
    const projectCoverage = computed(() => {
      let instrumented = 0;
      let executed = 0;
      let measuredFiles = 0;
      rawData.value.forEach((file) => {
        if (file.instrumentedLines === undefined || file.instrumentedLines === null) return;
        if (!file.instrumentedLines && file.unmeasuredLineNumbers?.length) return;
        measuredFiles++;
        instrumented += file.instrumentedLines;
        executed += file.coveredLines || 0;
      });
      return {
        instrumented,
        executed,
        measuredFiles,
        totalFiles: rawData.value.length,
        pct: instrumented ? executed / instrumented : undefined
      };
    });

    const formatClock = (epochMillis: number) => {
      if (!epochMillis) return '';
      return new Date(epochMillis).toLocaleTimeString(undefined, {
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit'
      });
    };

    const formatStamp = (epochMillis: number) => {
      if (!epochMillis) return 'unknown';
      return new Date(epochMillis).toLocaleString(undefined, {
        year: 'numeric',
        month: 'short',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit'
      });
    };

    // Recomputed on a ticker so "updated Ns ago" stays honest without a payload arriving.
    const nowTick = ref(Date.now());
    const nowTicker = window.setInterval(() => (nowTick.value = Date.now()), 1000);
    onUnmounted(() => window.clearInterval(nowTicker));

    const generatedAtLabel = computed(() => formatStamp(reportGeneratedAt.value));

    const lastUpdateLabel = computed(() => {
      if (!lastUpdateAt.value) return '';
      const seconds = Math.max(0, Math.round((nowTick.value - lastUpdateAt.value) / 1000));
      if (seconds < 60) return `${seconds}s ago`;
      const minutes = Math.round(seconds / 60);
      return minutes < 60 ? `${minutes}m ago` : `${Math.round(minutes / 60)}h ago`;
    });

    const baselineLabel = computed(() => formatClock(diffState.startedAt.value));

    const excludedLabel = computed(() =>
      excludedPrefixes.value.length ? excludedPrefixes.value.join(', ') : 'none'
    );

    const unmeasuredFiles = computed(
      () => projectCoverage.value.totalFiles - projectCoverage.value.measuredFiles
    );

    const getHeatmapColor = (count: number) => {
      return calculateHeatmapColor(count, globalMax.value);
    };

    // One affordance for orientation. The sheet is the reference card - the boundaries and the
    // marks, readable in place - and the tour is the guided pass over the same facts on the live
    // report. Launching the tour closes the sheet: the tour highlights elements the backdrop would
    // otherwise cover, and the last step points back at the button that opens it again.
    const howToReadOpen = ref(false);
    const openHowToRead = () => { howToReadOpen.value = true; };
    const closeHowToRead = () => { howToReadOpen.value = false; };
    const startHowToReadTour = () => {
      howToReadOpen.value = false;
      startTour();
    };

    const targetLine = ref<number | null>(null);

    // Positioned from the row itself rather than from line number times row height. Still not
    // scrollIntoView, which also scrolls horizontally and throws away the reader's column.
    const scrollToLine = (line: number) => {
      nextTick(() => {
        const scroller = document.querySelector('.code-scroller') as HTMLElement | null;
        if (!scroller) return;
        const row = scroller.querySelector(`[data-line="${line}"]`) as HTMLElement | null;
        scroller.scrollTop = row ? Math.max(0, row.offsetTop - 100) : Math.max(0, (line - 5) * 20);
      });
    };

    return {
      fileTree,
      selectedFile,
      showAll,
      toggleShowAll,
      showAggregates,
      showBraceCounts,
      toggleShowBraceCounts,
      isCountHidden,
      toggleShowAggregates,
      sidebarWidth,
      isResizing,
      startResizing,
      treeContainer,
      highlightedCode,
      highlightedLines,
      totalFiles,
      totalExecutions,
      globalMax,
      selectFile,
      getExecutionCount,
      getHeatmapColor,
      formatCount,
      formatBigCount,
      formatCoverage,
      isNeverExecuted,
      isUnmeasured: (lineNum: number) => unmeasuredLineSet.value.has(lineNum),
      projectCoverage,
      generatedAtLabel,
      lastUpdateLabel,
      baselineLabel,
      excludedLabel,
      unmeasuredFiles,
      refreshCount,
      selectedFileExcluded,
      selectedFileCoveragePct,
      selectedFileCoverageColor,
      showSelectedFileCoverage,
      selectedFileCoverageTitle,
      toggleTheme,
      isDarkMode,
      isLive,
      liveError,
      toggleDiffMode,
      stopDiffMode,
      isDiffModeActive: diffState.active,
      startTour,
      howToReadOpen,
      openHowToRead,
      closeHowToRead,
      startHowToReadTour,
      selectFileFromTree,
      unreconciled,
      classLoads,
      unmeasuredTitle: computed(() => unmeasuredText(selectedFile.value)),
      targetLine
    };
  }
}).mount('#app');
