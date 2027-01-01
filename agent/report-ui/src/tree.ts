/**
 * The source tree: projects, folders and files with their counts and coverage, built from a
 * snapshot's files and project graph. Its styles are injected once on import.
 */
/// <reference types="vite/client" />
import { computed, defineComponent, inject, reactive, ref, type ComputedRef, type InjectionKey } from 'vue';
import treeCss from './tree.css?inline';

const treeStyle = document.createElement('style');
treeStyle.textContent = treeCss;
document.head.appendChild(treeStyle);

export interface FileData {
  path: string;
  counts: Record<string, number>;
  content?: string | null;
  project?: string;
  instrumentedLines?: number;
  coveredLines?: number;
  coveragePct?: number;
  instrumentedLineNumbers?: number[];
  /** Lines of classes that loaded without counters; whether they ran is unknown. */
  unmeasuredLineNumbers?: number[];
  unmeasuredReason?: string;
  /** Access flags of the file's top-level type; picks its tree icon. */
  classAccess?: number;
}

const sourceProject = (file: FileData) => (file.project || '').trim() || 'unknown';

export const fileNodePath = (file: FileData) => `${sourceProject(file)}/${file.path}`;

export interface ProjectGraphNode {
  id: string;
  project?: string;
  name?: string;
  role?: string;
}

export interface ProjectGraphEdge {
  from: string;
  to: string;
}

export interface ProjectGraph {
  root?: string;
  nodes?: ProjectGraphNode[];
  edges?: ProjectGraphEdge[];
}


export interface TreeNode {
  name: string;
  path: string;
  depth: number;
  children: TreeNode[] | null;
  lines: string[];
  counts: Record<string, number>;
  totalCount: number;
  formattedTotal: string;
  flash: boolean;
  filePath?: string;
  project?: string;
  instrumentedLines?: number;
  coveredLines?: number;
  coveragePct?: number;
  instrumentedLineNumbers?: number[];
  /** Lines of classes that loaded without counters; whether they ran is unknown. */
  unmeasuredLineNumbers?: number[];
  unmeasuredReason?: string;
  excluded?: boolean;
  isProject?: boolean;
}


export const POLL_INTERVAL = 2000;


export const FLASH_FADE_MS = Math.min(5000, Math.max(2000, POLL_INTERVAL - 500));


export const formatCount = (count: number) => {
  if (count >= 1000000000) return (count / 1000000000).toFixed(2) + 'B';
  if (count >= 1000000) return (count / 1000000).toFixed(2) + 'M';
  if (count >= 10000) return (count / 1000).toFixed(1) + 'k';
  return count.toString();
};


// Package prefixes the profiled build excluded from instrumentation. Reported so the tree can
// say "excluded" rather than showing an excluded package as unused.
export const excludedPrefixes = ref<string[]>([]);

// Anchored prefix match, so org.foo never matches org.foobar.
export const isExcludedPath = (path?: string) => {
  if (!path || !excludedPrefixes.value.length) return false;
  const dotted = path.replace(/\.java$/, '').replace(/\//g, '.');
  return excludedPrefixes.value.some(
    prefix => dotted === prefix || dotted.startsWith(prefix + '.')
  );
};


const projectRanks = (graph?: ProjectGraph) => {
  const ranks = new Map<string, number>();
  if (!graph?.root) return ranks;

  const outgoing = new Map<string, string[]>();
  for (const edge of graph.edges || []) {
    const targets = outgoing.get(edge.from) || [];
    targets.push(edge.to);
    outgoing.set(edge.from, targets);
  }

  const queue = [graph.root];
  const seen = new Set<string>();
  while (queue.length) {
    const id = queue.shift()!;
    if (seen.has(id)) continue;
    seen.add(id);
    ranks.set(id, ranks.size);
    for (const next of outgoing.get(id) || []) queue.push(next);
  }

  // Nodes that are present in the graph but unreachable from its root still sort after the
  // reachable DAG; this keeps malformed or optional build-tool metadata from hiding files.
  for (const node of graph.nodes || []) {
    if (!ranks.has(node.id)) ranks.set(node.id, ranks.size);
  }
  return ranks;
};


// Shared State for Diff Mode
export const diffState = {
  active: ref(false),
  baseline: ref<Map<string, Record<string, number>>>(new Map()),
  // When the baseline was taken. In diff mode every count means "since this moment", which the
  // report otherwise never states.
  startedAt: ref(0)
};


// A source file's icon names the kind of type it declares, the way an IDE does, instead of calling
// everything a class. The letter is the whole signal: same plate, same size, one glyph and one
// colour apart, so a tree of two hundred files stays scannable.
const classBadge = (letter: string, colour: string, outlined = false, size = 9) =>
  `<svg width="16" height="16" viewBox="0 0 16 16" fill="none" xmlns="http://www.w3.org/2000/svg">` +
  `<rect x="2" y="2" width="12" height="12" rx="2" ${
    outlined ? `fill="none" stroke="${colour}" stroke-width="1.5"` : `fill="${colour}"`
  }/>` +
  // The plate spans 2..14, so its centre is 8 on both axes. The glyph is anchored a pixel above
  // that: 'central' splits the font's full em box, descender space included, and these badges only
  // ever carry capitals and '@', so splitting the em leaves the ink sitting low. Horizontally the
  // advance width is centred and needs no correction.
  `<text x="8" y="7" text-anchor="middle" dominant-baseline="central" ` +
  `fill="${outlined ? colour : 'white'}" font-family="Arial, Helvetica, sans-serif" ` +
  `font-size="${size}" font-weight="bold">${letter}</text></svg>`;

export const ICONS = {
  FOLDER_OPEN: `<svg width="16" height="16" viewBox="0 0 16 16" fill="none" xmlns="http://www.w3.org/2000/svg"><path d="M1.5 4.5V13.5H14.5V6.5H8.5L6.5 4.5H1.5Z" fill="#9AA7B0" stroke="#9AA7B0" stroke-width="1" stroke-linejoin="round"/><path d="M1.5 6.5L14.5 6.5L13.5 13.5L2.5 13.5L1.5 6.5Z" fill="#C0C7CE"/></svg>`,
  FOLDER_CLOSED: `<svg width="16" height="16" viewBox="0 0 16 16" fill="none" xmlns="http://www.w3.org/2000/svg"><path d="M1.5 3.5V12.5H14.5V5.5H8.5L6.5 3.5H1.5Z" fill="#9AA7B0" stroke="#9AA7B0" stroke-width="1" stroke-linejoin="round"/></svg>`,
  JAVA_FILE: classBadge('C', '#4078C0'),
  INTERFACE: classBadge('I', '#3C9A5F'),
  ENUM: classBadge('E', '#C77D2E'),
  ANNOTATION: classBadge('@', '#A99424', false, 8),
  RECORD: classBadge('R', '#8A63B8'),
  ABSTRACT_CLASS: classBadge('C', '#5C8FD6', true),
  PROJECT: `<svg width="16" height="16" viewBox="0 0 16 16" fill="none" xmlns="http://www.w3.org/2000/svg"><rect x="2" y="2" width="12" height="12" rx="1" fill="#62B543"/><path d="M5 5H11V11H5V5Z" fill="white" fill-opacity="0.3"/><text x="5" y="11" fill="white" font-family="Arial" font-size="8" font-weight="bold">P</text></svg>`
};


// Roll folder coverage up from the files beneath it, summing lines rather than averaging
// percentages so a 2000-line class cannot be outvoted by a 3-line one. Returns the folder's
// [instrumented, covered] totals; folders containing no measured file stay blank.
const rollupCoverage = (nodes: TreeNode[]): [number, number] => {
  let instrumented = 0;
  let covered = 0;
  for (const node of nodes) {
    if (node.children) {
      const [childInstrumented, childCovered] = rollupCoverage(node.children);
      node.instrumentedLines = childInstrumented || undefined;
      node.coveredLines = childInstrumented ? childCovered : undefined;
      node.coveragePct = childInstrumented ? childCovered / childInstrumented : undefined;
      instrumented += childInstrumented;
      covered += childCovered;
    } else {
      instrumented += node.instrumentedLines || 0;
      covered += node.coveredLines || 0;
    }
  }
  return [instrumented, covered];
};

export const buildTree = (files: FileData[], graph?: ProjectGraph): TreeNode[] => {
  const root: TreeNode[] = [];
  const ranks = projectRanks(graph);
  const filesByProject = new Map<string, FileData[]>();
  files.forEach((file) => {
    const project = sourceProject(file);
    const projectFiles = filesByProject.get(project) || [];
    projectFiles.push(file);
    filesByProject.set(project, projectFiles);
  });

  const projectNames = Array.from(filesByProject.keys());
  // Every lookup scans the whole node list, and the sort comparators below call it once per
  // comparison. Memoize per buildTree run so a large dependency graph is walked once, not
  // O(projects x nodes x log projects) times.
  const nodeForProjectCache = new Map<string, ProjectGraphNode | undefined>();
  const resolveGraphNode = (project: string) => {
    const nodes = graph?.nodes || [];
    const exact = nodes.filter((candidate) => candidate.project === project);
    if (exact.length === 1) return exact[0];

    // Source archives are labelled from their filename (for example nitrite-5.3.0), while
    // build graph nodes are labelled by artifactId (nitrite). Prefer the longest matching label
    // so an archive such as foo-bar-1.0 maps to foo-bar rather than the shorter foo prefix.
    const candidates = nodes.filter(
      (candidate) =>
        candidate.role === 'dependency' &&
        candidate.project &&
        project.startsWith(`${candidate.project}-`)
    );
    const longestLength = Math.max(0, ...candidates.map((candidate) => candidate.project!.length));
    const longest = candidates.filter((candidate) => candidate.project!.length === longestLength);
    return longest.length === 1 ? longest[0] : undefined;
  };
  const graphNodeForProject = (project: string) => {
    if (nodeForProjectCache.has(project)) return nodeForProjectCache.get(project);
    const node = resolveGraphNode(project);
    nodeForProjectCache.set(project, node);
    return node;
  };
  const rankCache = new Map<string, number>();
  const rankForProject = (project: string) => {
    const cached = rankCache.get(project);
    if (cached !== undefined) return cached;
    const node = graphNodeForProject(project);
    const rank = node ? ranks.get(node.id) ?? Number.MAX_SAFE_INTEGER : Number.MAX_SAFE_INTEGER;
    rankCache.set(project, rank);
    return rank;
  };
  const sourceProjectForNode = new Map<string, string>();
  projectNames.forEach((project) => {
    const node = graphNodeForProject(project);
    if (node) sourceProjectForNode.set(node.id, project);
  });

  // The source files are the visibility boundary. Project graph edges are used only when both
  // endpoints have configured source files; a resolved dependency such as micronaut-core never
  // becomes a tree node merely because it is present in the build graph.
  const visibleParents = new Map<string, Set<string>>();
  (graph?.edges || []).forEach((edge) => {
    const from = sourceProjectForNode.get(edge.from);
    const to = sourceProjectForNode.get(edge.to);
    if (!from || !to || from === to || !filesByProject.has(from) || !filesByProject.has(to)) return;
    const parents = visibleParents.get(to) || new Set<string>();
    parents.add(from);
    visibleParents.set(to, parents);
  });

  const projectParent = new Map<string, string>();
  projectNames.forEach((project) => {
    const candidates = Array.from(visibleParents.get(project) || []).sort((a, b) => {
      const rankA = rankForProject(a);
      const rankB = rankForProject(b);
      if (rankA !== rankB) return rankA - rankB;
      return a.toLowerCase().localeCompare(b.toLowerCase());
    });
    if (candidates.length) projectParent.set(project, candidates[0]);
  });

  // A build graph is a DAG, but malformed metadata should not create a recursive Vue tree. Break
  // a cycle at the later-ranked project and let it remain a top-level source project.
  projectParent.forEach((parent, project) => {
    const seen = new Set<string>([project]);
    let current = parent;
    while (projectParent.has(current)) {
      if (seen.has(current)) {
        projectParent.delete(project);
        break;
      }
      seen.add(current);
      current = projectParent.get(current)!;
    }
  });

  const createNode = (name: string, path: string, depth: number, children: TreeNode[] | null) =>
    reactive({
      name,
      path,
      depth,
      children,
      lines: [],
      counts: {},
      totalCount: 0,
      formattedTotal: '',
      flash: false
    }) as TreeNode;

  const buildProjectTree = (project: string, projectFiles: FileData[], depth: number, path: string) => {
    const projectNode = createNode(project, path, depth, []);
    projectNode.project = project;
    projectNode.isProject = true;

    const sortedFiles = [...projectFiles].sort((a, b) =>
      a.path.toLowerCase().localeCompare(b.path.toLowerCase())
    );
    sortedFiles.forEach((file) => {
      const parts = file.path.split('/');
      let currentLevel = projectNode.children!;
      let currentPath = project;

      const fileSum = Object.values(file.counts).reduce((a, b) => a + b, 0);

      parts.forEach((segment, index) => {
        currentPath += '/' + segment;
        const isFile = index === parts.length - 1;
        let node = currentLevel.find((n) => n.name === segment && n.depth === depth + index + 1);
        if (!node) {
          node = createNode(segment, currentPath, depth + index + 1, isFile ? null : []);
          currentLevel.push(node);
        }

        node.totalCount += fileSum;
        node.formattedTotal = formatCount(node.totalCount);

        if (isFile) {
          node.filePath = file.path;
          node.project = file.project;
          // The counts-only payload (execution-report.json, the JSONP live feed and the deltas
          // stream) carries no source content by design. Rendering the tree from one must not
          // throw - the file simply has no source to show.
          node.lines = file.content ? file.content.split(/\r?\n/) : [];
          node.counts = file.counts;
          node.instrumentedLines = file.instrumentedLines;
          node.coveredLines = file.coveredLines;
          node.coveragePct = file.coveragePct;
          node.instrumentedLineNumbers = file.instrumentedLineNumbers;
          node.unmeasuredLineNumbers = file.unmeasuredLineNumbers;
          node.unmeasuredReason = file.unmeasuredReason;
        } else {
          currentLevel = node.children!;
        }
      });
    });

    return projectNode;
  };

  const projectNodes = new Map<string, TreeNode>();
  const sortedProjects = [...projectNames].sort((a, b) => {
    const rankA = rankForProject(a);
    const rankB = rankForProject(b);
    if (rankA !== rankB) return rankA - rankB;
    return a.toLowerCase().localeCompare(b.toLowerCase());
  });
  sortedProjects.forEach((project) => {
    projectNodes.set(project, buildProjectTree(project, filesByProject.get(project)!, 0, project));
  });

  sortedProjects.forEach((project) => {
    const node = projectNodes.get(project)!;
    const parent = projectParent.get(project);
    if (parent && projectNodes.has(parent)) {
      const parentNode = projectNodes.get(parent)!;
      const shiftDepth = (nested: TreeNode[], delta: number) => {
        nested.forEach((child) => {
          child.depth += delta;
          if (child.children) shiftDepth(child.children, delta);
        });
      };
      const depthDelta = parentNode.depth + 1 - node.depth;
      node.depth += depthDelta;
      shiftDepth(node.children || [], depthDelta);
      node.path = `${parentNode.path}::${project}`;
      parentNode.children!.push(node);
    } else {
      root.push(node);
    }
  });

  const sortChildren = (nodes: TreeNode[]) => {
    nodes.sort((a, b) => {
      if (a.isProject !== b.isProject) return a.isProject ? 1 : -1;
      const rankA = a.isProject ? rankForProject(a.name) : Number.MAX_SAFE_INTEGER;
      const rankB = b.isProject ? rankForProject(b.name) : Number.MAX_SAFE_INTEGER;
      if (rankA !== rankB) return rankA - rankB;
      return a.name.toLowerCase().localeCompare(b.name.toLowerCase());
    });
    nodes.forEach((node) => {
      if (node.children) sortChildren(node.children);
    });
  };
  sortChildren(root);

  const flatten = (nodes: TreeNode[]) => {
    for (let i = 0; i < nodes.length; i++) {
      const node = nodes[i];
      if (node.children) {
        if (!node.isProject && node.depth > 0 && node.children.length === 1 && node.children[0].children) {
          const child = node.children[0];
          node.name = node.name + '.' + child.name;
          node.path = child.path;
          node.children = child.children;
          i--;
          continue;
        }
        flatten(node.children);
      }
    }
  };

  flatten(root);
  const rollupTotals = (nodes: TreeNode[]): number => {
    let total = 0;
    nodes.forEach((node) => {
      if (node.children) {
        node.totalCount = rollupTotals(node.children);
        node.formattedTotal = formatCount(node.totalCount);
      }
      total += node.totalCount;
    });
    return total;
  };
  rollupTotals(root);
  rollupCoverage(root);
  refreshTreeMax(root);
  return root;
};

export const updateTreeData = (nodes: TreeNode[], newFiles: FileData[]) => {
  const fileMap = new Map(
    newFiles.map((f) => {
      const project = (f.project || 'unknown').trim() || 'unknown';
      return [`${project}::${f.path}`, f];
    })
  );

  const traverse = (nodeList: TreeNode[]): number => {
    let total = 0;
    for (const node of nodeList) {
      const oldTotal = node.totalCount || 0;
      if (node.children) {
        // Folder: aggregate from children
        const folderSum = traverse(node.children);
        node.totalCount = folderSum;
        node.formattedTotal = formatCount(folderSum);
        total += folderSum;
      } else {
        // Leaf (File): update from incoming data
        const project = node.project || 'unknown';
        const lookupPath = node.filePath || node.path;
        const key = lookupPath ? `${project}::${lookupPath}` : undefined;
        const newData = key ? fileMap.get(key) : undefined;
        
        if (newData) {
          const newSum = Object.values(newData.counts).reduce((a, b) => a + b, 0);
          
          node.counts = newData.counts;
          node.totalCount = newSum;
          node.formattedTotal = formatCount(newSum);
          node.instrumentedLines = newData.instrumentedLines;
          node.coveredLines = newData.coveredLines;
          node.coveragePct = newData.coveragePct;
          node.instrumentedLineNumbers = newData.instrumentedLineNumbers;
          node.unmeasuredLineNumbers = newData.unmeasuredLineNumbers;
          node.unmeasuredReason = newData.unmeasuredReason;
          
          if (newSum > oldTotal && oldTotal > 0) {
            node.flash = true;
            setTimeout(() => (node.flash = false), FLASH_FADE_MS);
          }
        }
        total += node.totalCount;
      }
    }
    return total;
  };
  traverse(nodes);
  rollupCoverage(nodes);
  refreshTreeMax(nodes);
};

// The tree's count column is coloured on its own scale. Tree cells hold cumulative file and
// folder totals, which are orders of magnitude larger than the single-line counts the gutter
// heatmap ranges over; sharing one scale would flatten every row in the tree to the cool end.
// Deliberately a plain variable, not a ref. It is recomputed as part of building or updating the
// tree, and both of those already drive a render, so nothing needs to react to it. Making it
// reactive and writing it from buildTree - which runs inside the fileTree computed - invalidated
// every node's colour on each rebuild; moving that write into a watcher instead forced the
// computed to evaluate eagerly, rebuilding nodes and discarding the flash flags live updates set.
let treeMax = 1;

const refreshTreeMax = (nodes: TreeNode[]) => {
  let max = 1;
  const walk = (list: TreeNode[]) => {
    list.forEach(node => {
      if (node.totalCount > max) max = node.totalCount;
      if (node.children) walk(node.children);
    });
  };
  walk(nodes);
  treeMax = max;
};

// Coverage is deliberately quieter than execution frequency. Frequency owns the heat ramp; a bar
// that borrowed it would put a fully-used class and the hottest line on the same alarming red, and
// leave the report with two meanings for one colour. Three muted steps instead: legible at a
// glance, never competing with a hot line for attention.
export const calculateCoverageColor = (coveragePct?: number, excluded?: boolean) => {
  if (excluded) return 'var(--gutter-text)';
  if (coveragePct === undefined || coveragePct === null || !isFinite(coveragePct)) {
    return 'var(--gutter-text)';
  }
  const coverage = Math.max(0, Math.min(1, coveragePct));
  if (coverage >= 0.7) return '#7ba05b';
  if (coverage >= 0.35) return '#a89a4e';
  return '#8a6a4a';
};

// The ramp now paints text, not a filled chip, so lightness is chosen per theme rather than fixed
// at the mid-point that only ever had to survive behind white glyphs. Green is intrinsically the
// most luminous hue on this ramp and red the least, so one lightness cannot serve both themes:
// 62% keeps the red end above 4.5:1 on the dark gutter, 25% keeps the green end above it on the
// light one. Any change here has to be re-checked at BOTH ends against both gutter backgrounds.
// A ref rather than a plain binding: every count colour in the tree and the gutter is a computed
// over this function, and they have to repaint when the theme flips.
const heatRampLightness = ref(62);

export const setHeatRampTheme = (dark: boolean) => {
  heatRampLightness.value = dark ? 62 : 25;
};

export const calculateHeatmapColor = (count: number, max: number) => {
  if (!count) return 'transparent';
  const logCount = Math.log1p(count);
  const logMax = Math.log1p(max || 1);
  const ratio = logCount / logMax;
  const hue = 120 * (1 - ratio);
  return `hsl(${hue}, 85%, ${heatRampLightness.value}%)`;
};


const getCollapsedFolders = () => {
  try {
    return new Set<string>(JSON.parse(localStorage.getItem('collapsedFolders') || '[]'));
  } catch (e) {
    return new Set<string>();
  }
};

const collapsedFolders = ref<Set<string>>(getCollapsedFolders());

const saveCollapsedFolders = () => {
  try {
    localStorage.setItem('collapsedFolders', JSON.stringify(Array.from(collapsedFolders.value)));
  } catch (e) {
    // Ignore storage errors
  }
};

interface DiffStats {
  total: number;
  instrumented: number;
  covered: number;
}

// One cached computed per node, parents summing their children's, so an update counts each file
// once however many ancestors, badges and totals read it.
const diffStatsCache = new WeakMap<TreeNode, ComputedRef<DiffStats>>();

const diffStats = (node: TreeNode): DiffStats => {
  let stats = diffStatsCache.get(node);
  if (!stats) {
    stats = computed(() => (node.children ? sumDiffStats(node.children) : fileDiffStats(node)));
    diffStatsCache.set(node, stats);
  }
  return stats.value;
};

const sumDiffStats = (nodes: TreeNode[]) =>
  nodes.reduce<DiffStats>(
    (sum, node) => {
      const stats = diffStats(node);
      sum.total += stats.total;
      sum.instrumented += stats.instrumented;
      sum.covered += stats.covered;
      return sum;
    },
    { total: 0, instrumented: 0, covered: 0 }
  );

// Coverage in diff mode answers the same question the counts do: what happened since the reset,
// not since the process started. Executed lines are recounted against the baseline and divided by
// the unchanged instrumented-line denominator, so a lap that touches nothing reads 0% rather than
// carrying the cumulative figure forward.
const fileDiffStats = (node: TreeNode): DiffStats => {
  const baseline = diffState.baseline.value.get(node.path);
  const instrumented = node.instrumentedLines || 0;
  let total = 0;
  let covered = 0;
  Object.entries(node.counts || {}).forEach(([line, count]) => {
    const increment = (Number(count) || 0) - (Number(baseline?.[line]) || 0);
    if (increment <= 0) return;
    total += increment;
    if (instrumented) covered++;
  });
  return { total, instrumented, covered };
};

/** Why nothing counted the file's unmeasured lines. Reports that predate the reason have none. */
export const unmeasuredText = (node?: TreeNode | null): string =>
  'Not measured: ' + (node?.unmeasuredReason || 'loaded without line counters');

/** Executed over measured lines, naming apart the lines nothing could count. */
export const coverageSummary = (node: TreeNode): string => {
  const unmeasured = node.unmeasuredLineNumbers?.length || 0;
  if (!node.instrumentedLines && unmeasured) return unmeasuredText(node);
  if (node.instrumentedLines === undefined || node.instrumentedLines === null) {
    return 'No instrumented-line inventory for this file';
  }
  const executed = `${node.coveredLines || 0}/${node.instrumentedLines} lines executed`;
  return unmeasured ? `${executed}, ${unmeasured} not measured` : executed;
};

export const diffCoverage = (node: TreeNode): { instrumented: number; covered: number } =>
  diffStats(node);

export const diffTotal = (node: TreeNode): number => diffStats(node).total;


// The source file a class was declared in: nested and local classes share the outer file but
// keep their own class identity in the summary.
export const declaringSourceKey = (className: string) =>
  className.replace(/\./g, '/').split('$')[0];

// Java class access flags, as they appear in the class file the inventory was scanned from.
const ACC_INTERFACE = 0x0200;
const ACC_ABSTRACT = 0x0400;
const ACC_ANNOTATION = 0x2000;
const ACC_ENUM = 0x4000;
const ACC_RECORD = 0x10000;

// Order matters: an annotation is also an interface, and an enum is also final-ish sugar over a
// class, so the most specific kind has to be tested first or every annotation reads as an
// interface. A record that the scanner did not flag simply falls through to class, which is the
// honest answer rather than a guess.
const classKindIcon = (access: number) => {
  if (access & ACC_ANNOTATION) return ICONS.ANNOTATION;
  if (access & ACC_INTERFACE) return ICONS.INTERFACE;
  if (access & ACC_ENUM) return ICONS.ENUM;
  if (access & ACC_RECORD) return ICONS.RECORD;
  if (access & ACC_ABSTRACT) return ICONS.ABSTRACT_CLASS;
  return ICONS.JAVA_FILE;
};


// One icon per source file, taken from the top-level type it declares. Nested and local classes
// share the file and would otherwise fight over its icon, so only types with no '$' in their name
// are consulted. Files the inventory never saw keep the plain class badge: absent evidence is not
// evidence of a different kind.
export const classIconsFor = (methods: { className: string; classAccess?: number }[]) => {
  const icons = new Map<string, string>();
  methods.forEach((method) => {
    if (method.className.indexOf('$') !== -1) return;
    const key = declaringSourceKey(method.className);
    if (!icons.has(key)) icons.set(key, classKindIcon(Number(method.classAccess) || 0));
  });
  return icons;
};

/** The page's file icons by declaring source, provided by whichever app mounts the tree. */
export const CLASS_ICONS: InjectionKey<ComputedRef<Map<string, string>>> = Symbol('classIcons');
export const FILE_FLASHES: InjectionKey<ReadonlyMap<string, ReturnType<typeof setTimeout>>> = Symbol('fileFlashes');

export const TreeNode = defineComponent({
  name: 'TreeNode',
  props: {
    node: { type: Object as () => TreeNode, required: true },
    selectedPath: { type: String, required: true },
    showAggregates: { type: Boolean, required: true }
  },
  emits: ['select'],
  setup(props, { emit }) {
    const classIcons = inject(CLASS_ICONS, computed(() => new Map<string, string>()));
    const fileFlashes = inject(FILE_FLASHES, undefined);
    const flash = computed(() => props.node.flash || fileFlashes?.has(props.node.path));
    const isFolder = computed(() => !!props.node.children && props.node.children.length > 0);
    const isOpen = computed(() => !collapsedFolders.value.has(props.node.path));
    
    const icon = computed(() => {
      if (!isFolder.value) {
        const source = (props.node.filePath || props.node.path).replace(/\.java$/, '');
        return classIcons.value.get(source) || ICONS.JAVA_FILE;
      }
      if (props.node.isProject) return ICONS.PROJECT;
      return isOpen.value ? ICONS.FOLDER_OPEN : ICONS.FOLDER_CLOSED;
    });

    const toggle = () => {
      if (isFolder.value) {
        if (collapsedFolders.value.has(props.node.path)) {
          collapsedFolders.value.delete(props.node.path);
        } else {
          collapsedFolders.value.add(props.node.path);
        }
        saveCollapsedFolders();
      } else {
        emit('select', props.node);
      }
    };

    const count = computed(() => diffState.active.value ? diffTotal(props.node) : props.node.totalCount);
    const displayCount = computed(() =>
      diffState.active.value ? formatCount(count.value) : props.node.formattedTotal || formatCount(count.value)
    );
    const countColor = computed(() => calculateHeatmapColor(count.value, treeMax));

    const isExcluded = computed(
      () => props.node.excluded || isExcludedPath(props.node.filePath || props.node.path)
    );

    const displayCoveragePct = computed(() => {
      if (!diffState.active.value) return props.node.coveragePct;
      const { instrumented, covered } = diffCoverage(props.node);
      return instrumented ? covered / instrumented : undefined;
    });

    // Shown under the same rule as the count: a folder figure is an aggregate, so it appears only
    // when aggregates are on.
    const showCoverage = computed(() => {
      if (isFolder.value && !props.showAggregates) return false;
      const coverage = displayCoveragePct.value;
      return isExcluded.value || (coverage !== undefined && coverage !== null);
    });

    const coverageColor = computed(() =>
      calculateCoverageColor(displayCoveragePct.value, isExcluded.value)
    );

    const coverageWidth = computed(() => {
      const coverage = displayCoveragePct.value;
      if (coverage === undefined || coverage === null || !isFinite(coverage)) return '0%';
      return `${Math.max(0, Math.min(1, coverage)) * 100}%`;
    });

    const handleChevronClick = (e: MouseEvent) => {
      e.stopPropagation();
      if (isFolder.value) {
        if (collapsedFolders.value.has(props.node.path)) {
          collapsedFolders.value.delete(props.node.path);
        } else {
          collapsedFolders.value.add(props.node.path);
        }
        saveCollapsedFolders();
      }
    };

    const coverageTitle = computed(() => {
      if (isExcluded.value) return 'Excluded from instrumentation by the profiled build';
      if (diffState.active.value) {
        const { instrumented, covered } = diffCoverage(props.node);
        if (!instrumented) return 'No instrumented-line inventory for this file';
        return `${covered}/${instrumented} lines executed since reset`;
      }
      return coverageSummary(props.node);
    });

    return {
      isOpen, isFolder, toggle, handleChevronClick, icon, displayCount,
      coverageTitle, isExcluded, displayCoveragePct, showCoverage, coverageColor, coverageWidth,
      countColor, flash
    };
  },
  template: `
    <div class="tree-node-wrapper" :class="{ 'is-folder': isFolder, 'is-open': isOpen }">
      <div
        class="tree-item"
        :class="{ active: node.path === selectedPath, flash }"
        @click="toggle"
        :data-testid="isFolder ? 'tree-folder' : 'tree-file'"
        :style="{ paddingLeft: (node.depth * 6 + 4) + 'px' }">
        
        <span v-if="isFolder" class="chevron" @click="handleChevronClick" data-testid="tree-chevron">
          {{ isOpen ? '▾' : '▸' }}
        </span>
        <span v-else class="chevron-spacer"></span>

        <span class="icon" v-html="icon"></span>
        <span class="node-name" data-testid="node-name" :title="node.name">{{ node.name }}</span>
        <span class="node-coverage" :title="coverageTitle">
          <span
            v-if="showCoverage"
            class="node-coverage-bar"
            data-testid="node-coverage"
            role="img"
            :aria-label="coverageTitle">
            <span
              v-if="!isExcluded"
              class="node-coverage-fill"
              :style="{ width: coverageWidth, backgroundColor: coverageColor }">
            </span>
            <span v-else class="node-coverage-excluded">x</span>
          </span>
        </span>
        <span class="node-count">
          <span
            v-if="node.totalCount > 0 && (!isFolder || showAggregates)"
            data-testid="node-count"
            :style="{ color: countColor }">
            {{ displayCount }}
          </span>
        </span>
      </div>
      <div v-if="isFolder && isOpen" class="tree-group">
        <tree-node
          v-for="child in node.children"
          :key="child.path"
          :node="child"
          :selected-path="selectedPath"
          :show-aggregates="showAggregates"
          @select="$emit('select', $event)">
        </tree-node>
      </div>
    </div>
  `
});
