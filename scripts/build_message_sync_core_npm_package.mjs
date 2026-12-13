#!/usr/bin/env node
/**
 * Assembles and strictly verifies the standalone pure-ESM npm package
 * `@botiverse/raft-message-sync-core` from `:message-sync-core`'s Kotlin/JS IR
 * `productionLibrary` distribution and packs a reproducible `.tgz` tarball via `npm pack`.
 *
 * Hard gates enforced (fail-closed):
 *  1. Reachable ESM graph only (zero dead/unused runtime stubs like coroutines/serialization/dom-compat).
 *  2. Zero top-level `await` (or top-level `for await`) in ANY shipped `.mjs` file, verified via
 *     TypeScript AST walk (with built-in negative self-tests) so Rolldown/Vite chunk merging stays intact.
 *  3. Pure ESM `package.json` contract (`"type": "module"`, `"sideEffects": false`, pure ESM `"exports"`
 *     with zero `require`/`cjs` entries, valid `"files"`, `"engines": { "node": ">=20" }`).
 *  4. Unpacked `.tgz` consumer verification: strict `tsc --noEmit` (`NodeNext`, `skipLibCheck: false`)
 *     plus real Node.js ESM execution covering `bigint > 2^53` round-tripping and all exported modules.
 *  5. Exact raw / `gzip -9` / `brotli -11` byte-size + SHA-256 report written to `package-metrics.json`.
 */

import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import zlib from 'node:zlib';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const REPO_ROOT = path.resolve(__dirname, '..');
const MODULE_LICENSE_PATH = 'compose/message-sync-core/LICENSE';

const ENTRY_MODULE = 'raft-message-sync-core.mjs';
const ENTRY_DTS = 'raft-message-sync-core.d.mts';
const PACKAGE_NAME = '@botiverse/raft-message-sync-core';

const FORBIDDEN_STUB_PATTERNS = [
  /kotlinx-coroutines/i,
  /kotlinx-serialization/i,
  /kotlinx-atomicfu/i,
  /kotlin_dom_api_compat/i,
];

function parseArgs(argv) {
  const args = {
    distDir: path.join(REPO_ROOT, 'compose/message-sync-core/build/dist/js/productionLibrary'),
    outDir: path.join(REPO_ROOT, 'compose/message-sync-core/build/npm-package'),
    tsDir: path.join(REPO_ROOT, 'compose/build/js/node_modules/typescript'),
    version: null,
  };
  for (let i = 0; i < argv.length; i += 1) {
    const flag = argv[i];
    const next = argv[i + 1];
    if (flag === '--dist-dir' && next) {
      args.distDir = path.resolve(next);
      i += 1;
    } else if (flag === '--out-dir' && next) {
      args.outDir = path.resolve(next);
      i += 1;
    } else if (flag === '--ts-dir' && next) {
      args.tsDir = path.resolve(next);
      i += 1;
    } else if (flag === '--version' && next) {
      args.version = next.trim();
      i += 1;
    } else if (flag === '--help' || flag === '-h') {
      console.log(
        [
          'Usage: node scripts/build_message_sync_core_npm_package.mjs [options]',
          '',
          'Options:',
          '  --version <semver>  Package version (default: 0.1.0-dev.<short-sha>)',
          '  --dist-dir <dir>    Kotlin/JS productionLibrary dist directory',
          '  --out-dir <dir>     Output directory for assembled package, .tgz, and metrics',
          '  --ts-dir <dir>      TypeScript package directory (default: compose/build/js/node_modules/typescript)',
        ].join('\n'),
      );
      process.exit(0);
    } else {
      throw new Error(`Unknown argument: ${flag}`);
    }
  }
  return args;
}

function getGitShaShort() {
  try {
    return execFileSync('git', ['rev-parse', '--short=10', 'HEAD'], {
      cwd: REPO_ROOT,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    }).trim();
  } catch {
    return 'unknown';
  }
}

function getGitShaFull() {
  try {
    return execFileSync('git', ['rev-parse', 'HEAD'], {
      cwd: REPO_ROOT,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    }).trim();
  } catch {
    return 'unknown';
  }
}

function validateSemver(version) {
  const semverRe = /^[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z.-]+)?(?:\+[0-9A-Za-z.-]+)?$/;
  if (!semverRe.test(version)) {
    throw new Error(`Invalid semver package version: '${version}'`);
  }
}

async function loadTypeScript(tsDir) {
  const tsLibPath = path.join(tsDir, 'lib', 'typescript.js');
  const tscBinPath = path.join(tsDir, 'bin', 'tsc');
  if (!fs.existsSync(tsLibPath) || !fs.existsSync(tscBinPath)) {
    throw new Error(
      `TypeScript compiler not found under '${tsDir}'. Run ':message-sync-core:jsBrowserProductionLibraryDistribution' first or pass --ts-dir.`,
    );
  }
  const mod = await import(pathToFileURL(tsLibPath).href);
  const ts = mod.default ?? mod;
  return { ts, tscBinPath };
}

function collectRelativeModuleSpecifiers(ts, fileName, sourceText) {
  const sf = ts.createSourceFile(fileName, sourceText, ts.ScriptTarget.Latest, true, ts.ScriptKind.JS);
  const specs = new Set();
  for (const stmt of sf.statements) {
    if (
      (ts.isImportDeclaration(stmt) || ts.isExportDeclaration(stmt)) &&
      stmt.moduleSpecifier &&
      ts.isStringLiteral(stmt.moduleSpecifier)
    ) {
      const spec = stmt.moduleSpecifier.text;
      if (spec.startsWith('./') || spec.startsWith('../')) {
        specs.add(spec);
      } else {
        throw new Error(`Unexpected bare/external import '${spec}' in ${fileName}; package must be zero-dependency.`);
      }
    }
  }
  return [...specs];
}

function collectReachableMjsFiles(ts, distDir, entryFile) {
  const visited = new Set();
  const queue = [entryFile];
  while (queue.length > 0) {
    const rel = queue.shift();
    if (visited.has(rel)) continue;
    const abs = path.join(distDir, rel);
    if (!fs.existsSync(abs)) {
      throw new Error(`Reachable module '${rel}' missing from dist directory '${distDir}'`);
    }
    visited.add(rel);
    const sourceText = fs.readFileSync(abs, 'utf8');
    for (const spec of collectRelativeModuleSpecifiers(ts, rel, sourceText)) {
      const resolved = path.posix.normalize(path.posix.join(path.posix.dirname(rel), spec));
      if (resolved.startsWith('..')) {
        throw new Error(`Relative import escapes dist root: '${spec}' in '${rel}'`);
      }
      if (!visited.has(resolved)) {
        queue.push(resolved);
      }
    }
  }
  const files = [...visited].sort();
  for (const file of files) {
    for (const pattern of FORBIDDEN_STUB_PATTERNS) {
      if (pattern.test(file)) {
        throw new Error(`Forbidden unused runtime stub '${file}' reached in ESM module graph`);
      }
    }
  }
  return files;
}

/**
 * Finds any top-level `await` expression or top-level `for await (...)` statement in an ES module.
 * Walks the TypeScript AST without descending into function-like scopes or class static blocks.
 */
function findTopLevelAwaits(ts, fileName, sourceText) {
  const sf = ts.createSourceFile(fileName, sourceText, ts.ScriptTarget.Latest, true, ts.ScriptKind.JS);
  const parseErrors = sf.parseDiagnostics ?? [];
  if (parseErrors.length > 0) {
    const messages = parseErrors.map((d) => ts.flattenDiagnosticMessageText(d.messageText, '\n')).join('; ');
    throw new Error(`JavaScript parse error in ${fileName}: ${messages}`);
  }

  const hits = [];

  function visit(node) {
    // Do not descend into function/method/arrow/accessor/static-block scopes where `await` is NOT top-level.
    if (
      ts.isFunctionDeclaration(node) ||
      ts.isFunctionExpression(node) ||
      ts.isArrowFunction(node) ||
      ts.isMethodDeclaration(node) ||
      ts.isConstructorDeclaration(node) ||
      ts.isGetAccessorDeclaration(node) ||
      ts.isSetAccessorDeclaration(node) ||
      ts.isClassStaticBlockDeclaration(node)
    ) {
      return;
    }

    if (ts.isAwaitExpression(node)) {
      const { line, character } = sf.getLineAndCharacterOfPosition(node.getStart(sf));
      hits.push({ kind: 'await', line: line + 1, column: character + 1 });
      return;
    }

    if (ts.isForOfStatement(node) && node.awaitModifier) {
      const { line, character } = sf.getLineAndCharacterOfPosition(node.getStart(sf));
      hits.push({ kind: 'for-await', line: line + 1, column: character + 1 });
      return;
    }

    ts.forEachChild(node, visit);
  }

  ts.forEachChild(sf, visit);
  return hits;
}

function selfTestTopLevelAwaitDetector(ts) {
  const hitAwait = findTopLevelAwaits(ts, 'selftest-tla.mjs', 'const x = await Promise.resolve(1);\nexport { x };');
  if (hitAwait.length !== 1 || hitAwait[0].kind !== 'await') {
    throw new Error(`AST detector self-test failed: did not catch top-level await (${JSON.stringify(hitAwait)})`);
  }
  const hitForAwait = findTopLevelAwaits(
    ts,
    'selftest-for-await.mjs',
    'for await (const item of items) { console.log(item); }',
  );
  if (hitForAwait.length !== 1 || hitForAwait[0].kind !== 'for-await') {
    throw new Error(
      `AST detector self-test failed: did not catch top-level for-await (${JSON.stringify(hitForAwait)})`,
    );
  }
  const nestedOk = findTopLevelAwaits(
    ts,
    'selftest-nested.mjs',
    'export async function ok(items) { const a = await Promise.resolve(1); for await (const x of items) {} return a; }',
  );
  if (nestedOk.length !== 0) {
    throw new Error(`AST detector self-test failed: false positive inside async function (${JSON.stringify(nestedOk)})`);
  }
}

function buildPackageReadme(version, sourceCommit) {
  return `# ${PACKAGE_NAME}

Pure ESM, zero-dependency message sync core compiled from \`botiverse/mobile\` (\`:message-sync-core\`, Kotlin/JS IR \`es2015\` + \`-Xes-long-as-bigint\`).

- **Version:** \`${version}\`
- **Source commit:** \`${sourceCommit}\`
- **Module format:** Pure ESM (\`"type": "module"\`, \`"sideEffects": false\`, zero CJS/\`require\`, **zero top-level \`await\`**)
- **64-bit sequence numbers:** Native JavaScript \`bigint\` (lossless above \`Number.MAX_SAFE_INTEGER\` / \`2^53\`)
- **Unsigned 64-bit revisions (\`bodyRevision\`, \`cardRevision\`):** Canonical decimal \`string\` (matches \`@botiverse/raft-sync-core\` \`uint64.ts\`)
- **License:** Apache-2.0 (see \`LICENSE\`)

## Chunk Isolation Rule (Web / \`botiverse/slock\`)

- **NEVER** re-export this package from \`@botiverse/raft-shared\`'s root entrypoint.
- Keep imports strictly inside authenticated messaging chunks so pre-auth startup and public Artifact pages (\`publicArtifactEntry\`) carry zero references to this package.

## 1B Pilot Usage: \`mergeMessageLattice\` (1:1 Shadow for Web \`mergeIncomingMessage\`)

\`\`\`ts
import {
  mergeMessageLattice,
  type MessageLatticeSnapshotInput,
} from '${PACKAGE_NAME}';

const existing: MessageLatticeSnapshotInput = {
  seq: 9007199254740993n,
  content: 'Deploy production?',
  bodyRevision: '4',
  cardRevision: '2',
  actionCardState: 'executed',
  actionCardConfirmationVersion: 1,
  isSaved: true,
  isThreadFollowed: true,
  unreadReplyCount: 3,
  hasResolvedQuotes: true,
  hasExternalMentionSpans: true,
  hasAttachments: true,
};

const incoming: MessageLatticeSnapshotInput = {
  content: 'Deploy production?',
  bodyRevision: '4',
  cardRevision: '3',
  actionCardState: 'prepared', // stale non-terminal copy
  actionCardConfirmationVersion: 1,
};

const merged = mergeMessageLattice(existing, incoming);
// merged.blockedActionCardRegression === true
// merged.preserveStoredActionCard === true
// merged.actionCardState === 'executed'
// merged.cardRevision === '2'
// merged.isSaved === true
\`\`\`

## Exported Surface

1. **Incoming Message & Version-First Merge Lattice**: \`mergeMessageLattice\`, \`evaluateVersionFirstMerge\`, \`evaluateThreadIdNonBodyEvolution\`, \`isTerminalActionCardState\`, \`isRegressingActionCardState\`, \`normalizeCanonicalBodyRevision\`, \`compareCanonicalBodyRevision\`, \`normalizeNonNegativeDecimalRevision\`, \`compareNonNegativeDecimalRevision\`, \`parseIso8601EpochMillisOrNull\`, \`normalizeMessagePreviewText\`, \`stripPreviewEllipsis\`, \`doesPreviewTextDifferFromCanonical\`.
2. **Segment / Gap Algebra & Coverage Planner**: \`evaluateMessageWindowSegment\`, \`isMessageBehindServerHistoryCutoff\`, \`shouldUseSilentFirstFrameCalibration\`, \`normalizeSyncSegments\`, \`mergeSyncSegments\`, \`deriveScopeCoverageSummary\`, \`planScopeGapFetch\`.
3. **Whole-Window Replacement Diff**: \`classifyMessageWindowDiff\`, \`evaluateWholeWindowReplacement\`.
4. **Unified Loading Arbiter**: \`resolveThreadUnifiedLoadingState\`.
5. **Partition Cascade Scope Eviction**: \`reconcileVisibleScopes\`, \`staleThreadPreviewScopeIdToDelete\`.
6. **Inbox Preview Extraction (\`slock#18192\`)**: \`extractInboxPreviewCandidates\`.
`;
}

function assertPureEsmPackageContract(pkgDir) {
  const pkgJsonPath = path.join(pkgDir, 'package.json');
  const pkg = JSON.parse(fs.readFileSync(pkgJsonPath, 'utf8'));

  if (pkg.name !== PACKAGE_NAME) {
    throw new Error(`Expected package name '${PACKAGE_NAME}', got '${pkg.name}'`);
  }
  if (pkg.type !== 'module') {
    throw new Error(`Expected "type": "module", got '${pkg.type}'`);
  }
  if (pkg.sideEffects !== false) {
    throw new Error(`Expected "sideEffects": false, got ${JSON.stringify(pkg.sideEffects)}`);
  }
  if ('main' in pkg) {
    throw new Error('Pure ESM package must not declare legacy CJS "main" field');
  }
  if (!pkg.exports || !pkg.exports['.']) {
    throw new Error('package.json missing "exports"."." entry');
  }
  const dotExport = pkg.exports['.'];
  if (dotExport.import !== './index.mjs' || dotExport.types !== './index.d.mts') {
    throw new Error(`Unexpected "exports"."." entry: ${JSON.stringify(dotExport)}`);
  }
  const exportKeys = Object.keys(dotExport).sort();
  if (JSON.stringify(exportKeys) !== JSON.stringify(['import', 'types'])) {
    throw new Error(`Pure ESM exports must only declare ['import', 'types'], got ${JSON.stringify(exportKeys)}`);
  }
  const serialized = JSON.stringify(pkg);
  if (/"require"\s*:|"cjs"\s*:|\.cjs\b/i.test(serialized)) {
    throw new Error('package.json must not contain require/cjs entries');
  }
  if (!Array.isArray(pkg.files) || pkg.files.length === 0) {
    throw new Error('package.json must declare a non-empty "files" whitelist');
  }
  for (const rel of pkg.files) {
    if (rel.endsWith('.cjs')) {
      throw new Error(`Forbidden CJS file listed in package.json files: ${rel}`);
    }
    const abs = path.join(pkgDir, rel);
    if (!fs.existsSync(abs)) {
      throw new Error(`File listed in package.json "files" does not exist: ${rel}`);
    }
  }
}

function measureBuffer(buf) {
  const gzip = zlib.gzipSync(buf, { level: 9 });
  const brotli = zlib.brotliCompressSync(buf, {
    params: { [zlib.constants.BROTLI_PARAM_QUALITY]: 11 },
  });
  return {
    rawBytes: buf.length,
    gzipBytes: gzip.length,
    brotliBytes: brotli.length,
  };
}

function formatKiB(bytes) {
  return `${(bytes / 1024).toFixed(2)} KiB`;
}

function runConsumerVerification(tgzPath, tscBinPath) {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'raft-msg-sync-core-verify-'));
  try {
    const scopeDir = path.join(tmpDir, 'node_modules', '@botiverse');
    const pkgInstallDir = path.join(scopeDir, 'raft-message-sync-core');
    fs.mkdirSync(scopeDir, { recursive: true });
    execFileSync('tar', ['-xzf', tgzPath, '-C', tmpDir], { stdio: 'pipe' });
    fs.renameSync(path.join(tmpDir, 'package'), pkgInstallDir);

    fs.writeFileSync(
      path.join(tmpDir, 'package.json'),
      JSON.stringify(
        {
          name: 'raft-message-sync-core-consumer-smoke',
          private: true,
          type: 'module',
        },
        null,
        2,
      ) + '\n',
    );

    fs.writeFileSync(
      path.join(tmpDir, 'tsconfig.json'),
      JSON.stringify(
        {
          compilerOptions: {
            target: 'ES2022',
            module: 'NodeNext',
            moduleResolution: 'NodeNext',
            strict: true,
            noEmit: true,
            skipLibCheck: false,
            exactOptionalPropertyTypes: false,
          },
          include: ['consumer-smoke.ts'],
        },
        null,
        2,
      ) + '\n',
    );

    const smokeTs = `import {
  classifyMessageWindowDiff,
  compareCanonicalBodyRevision,
  compareNonNegativeDecimalRevision,
  deriveScopeCoverageSummary,
  doesPreviewTextDifferFromCanonical,
  evaluateMessageWindowSegment,
  evaluateThreadIdNonBodyEvolution,
  evaluateVersionFirstMerge,
  evaluateWholeWindowReplacement,
  extractInboxPreviewCandidates,
  isMessageBehindServerHistoryCutoff,
  isRegressingActionCardState,
  isTerminalActionCardState,
  mergeMessageLattice,
  mergeSyncSegments,
  normalizeCanonicalBodyRevision,
  normalizeMessagePreviewText,
  normalizeNonNegativeDecimalRevision,
  normalizeSyncSegments,
  parseIso8601EpochMillisOrNull,
  planScopeGapFetch,
  reconcileVisibleScopes,
  resolveThreadUnifiedLoadingState,
  shouldUseSilentFirstFrameCalibration,
  staleThreadPreviewScopeIdToDelete,
  stripPreviewEllipsis,
  type InboxPreviewExtractInput,
  type MessageLatticeMergeResult,
  type MessageLatticeSnapshotInput,
  type MessageWindowProofInput,
  type MessageWindowRowSnapshotInput,
  type PartitionScopeDescriptorInput,
  type SyncMessageSegment,
} from '@botiverse/raft-message-sync-core';

const SEQ_BIG: bigint = 9007199254740993n;
const SEQ_BIG_NEXT: bigint = 9007199254740994n;
const SEQ_MAX: bigint = 9223372036854775807n;

const stored: MessageLatticeSnapshotInput = {
  seq: SEQ_BIG,
  content: 'Deploy?',
  bodyRevision: '10',
  cardRevision: '2',
  actionCardState: 'executed',
  actionCardConfirmationVersion: 1,
  isSaved: true,
  isThreadFollowed: true,
  unreadReplyCount: 2,
  hasResolvedQuotes: true,
  hasExternalMentionSpans: true,
  hasAttachments: true,
};

const incoming: MessageLatticeSnapshotInput = {
  content: 'Deploy?',
  bodyRevision: '10',
  cardRevision: '3',
  actionCardState: 'prepared',
  actionCardConfirmationVersion: 1,
};

const merged: MessageLatticeMergeResult = mergeMessageLattice(stored, incoming);
const _seqCheck: bigint | null | undefined = merged.seq;
void _seqCheck;

const proof: MessageWindowProofInput = {
  direction: 'latest',
  coveredAfterSeq: SEQ_BIG - 1n,
  coveredThroughSeq: SEQ_BIG_NEXT,
  completeThroughLatest: true,
  historyLimited: false,
};
const seg: SyncMessageSegment | null | undefined = evaluateMessageWindowSegment(proof);
const normalized = normalizeSyncSegments(seg ? [seg] : []);
const mergedSegs = mergeSyncSegments(normalized, {
  lowSeq: SEQ_BIG_NEXT + 1n,
  highSeq: SEQ_MAX,
  reachesOldest: false,
  headAtVerify: true,
});
const coverage = deriveScopeCoverageSummary({
  segments: mergedSegs,
  localCanonicalCount: 2,
  localPreviewCount: 0,
  historyLimited: false,
});
const plan = planScopeGapFetch({
  segments: mergedSegs,
  request: { kind: 'older', oldestLoadedSeq: SEQ_BIG },
});

const rowsPrev: MessageWindowRowSnapshotInput[] = [{ id: 'm1', seq: SEQ_BIG, content: 'a', bodyRevision: '1' }];
const rowsFresh: MessageWindowRowSnapshotInput[] = [
  { id: 'm1', seq: SEQ_BIG, content: 'a', bodyRevision: '1' },
  { id: 'm2', seq: SEQ_BIG_NEXT, content: 'b', bodyRevision: '1' },
];
const diffKind: string = classifyMessageWindowDiff(rowsPrev, rowsFresh);
const replacement = evaluateWholeWindowReplacement(rowsPrev, rowsFresh, proof);

const loading = resolveThreadUnifiedLoadingState({
  unifiedMessageStoreEnabled: true,
  silentFirstFrameCalibration: shouldUseSilentFirstFrameCalibration({
    unifiedMessageStoreEnabled: true,
    durableLastKnown: true,
    durableReachedOldest: false,
    mainLoadFailed: false,
    localReplyCount: 3,
    knownReplyCount: 3,
    hasTruncatedLocalReply: false,
    originReady: true,
  }),
  originLoading: false,
  replySkeletonLoading: false,
  olderLoading: true,
  newerLoading: false,
});

const scopes: PartitionScopeDescriptorInput[] = [
  { serverId: 's1', scopeKind: 'channel', scopeId: 'c1' },
];
const evicted = reconcileVisibleScopes('s1', scopes, []);
const staleThread = staleThreadPreviewScopeIdToDelete('t1', 't2');

const inboxInput: InboxPreviewExtractInput = {
  isThreadRow: false,
  isChannelOrDmRow: true,
  channelId: 'c1',
  channelScopeKind: 'channel',
  lastMessageId: 'm1',
  lastMessagePreview: 'hello',
  lastMessageBodyRevision: '5',
};
const parsedTs: bigint | null | undefined = parseIso8601EpochMillisOrNull('2026-12-07T19:30:00Z');
const previews = extractInboxPreviewCandidates(inboxInput, parsedTs ?? 0n);

void [
  compareCanonicalBodyRevision('10', '9'),
  compareNonNegativeDecimalRevision('0', '1'),
  doesPreviewTextDifferFromCanonical('hello world', 'hello…', true),
  evaluateThreadIdNonBodyEvolution('t1', 't2'),
  evaluateVersionFirstMerge({ content: 'a', bodyRevision: '1' }, { content: 'b', bodyRevision: '2' }),
  isMessageBehindServerHistoryCutoff('2025-01-01T00:00:00Z', true, '2026-01-01T00:00:00Z'),
  isRegressingActionCardState('executed', 'prepared'),
  isTerminalActionCardState('executed'),
  normalizeCanonicalBodyRevision('0010'),
  normalizeMessagePreviewText('  hi\\nthere '),
  normalizeNonNegativeDecimalRevision('000'),
  stripPreviewEllipsis('hello…'),
  coverage,
  plan,
  diffKind,
  replacement,
  loading,
  evicted,
  staleThread,
  previews,
];
`;

    fs.writeFileSync(path.join(tmpDir, 'consumer-smoke.ts'), smokeTs);

    // 1. Strict TypeScript type-check against unpacked npm tarball
    try {
      execFileSync(process.execPath, [tscBinPath, '-p', path.join(tmpDir, 'tsconfig.json')], {
        cwd: tmpDir,
        stdio: 'pipe',
        encoding: 'utf8',
      });
    } catch (err) {
      throw new Error(
        `tsc --noEmit consumer verification failed:\n${err.stdout ?? ''}\n${err.stderr ?? ''}`.trim(),
      );
    }

    // 2. Real Node.js ESM runtime execution against unpacked npm tarball
    const smokeMjs = `import assert from 'node:assert/strict';
import {
  compareCanonicalBodyRevision,
  deriveScopeCoverageSummary,
  evaluateMessageWindowSegment,
  evaluateWholeWindowReplacement,
  extractInboxPreviewCandidates,
  isRegressingActionCardState,
  isTerminalActionCardState,
  mergeMessageLattice,
  mergeSyncSegments,
  parseIso8601EpochMillisOrNull,
  planScopeGapFetch,
  reconcileVisibleScopes,
  resolveThreadUnifiedLoadingState,
  staleThreadPreviewScopeIdToDelete,
} from '@botiverse/raft-message-sync-core';

const SEQ_A = 9007199254740993n; // 2^53 + 1
const SEQ_B = 9007199254740994n; // 2^53 + 2
const SEQ_HIGH = 36028797018963978n;
const SEQ_MAX = 9223372036854775807n;

// 1. bigint > 2^53 + terminal Action Card regression guard + sticky/view-private preservation
assert.equal(isTerminalActionCardState('executed'), true);
assert.equal(isTerminalActionCardState('prepared'), false);
assert.equal(isRegressingActionCardState('executed', 'prepared', 1, 1), true);
assert.equal(isRegressingActionCardState('executed', 'prepared', 1, 2), false);

const blocked = mergeMessageLattice(
  {
    seq: SEQ_A,
    content: 'Deploy?',
    bodyRevision: '18446744073709551614',
    cardRevision: '2',
    actionCardState: 'executed',
    actionCardConfirmationVersion: 1,
    isSaved: true,
    isThreadFollowed: true,
    unreadReplyCount: 5,
    delegatedBy: 'assistant-1',
    hasResolvedQuotes: true,
    hasExternalMentionSpans: true,
    hasAttachments: true,
  },
  {
    content: 'Deploy?',
    bodyRevision: '18446744073709551614',
    cardRevision: '3',
    actionCardState: 'prepared',
    actionCardConfirmationVersion: 1,
  },
);
assert.equal(typeof blocked.seq, 'bigint');
assert.equal(blocked.seq, SEQ_A);
assert.equal(blocked.blockedActionCardRegression, true);
assert.equal(blocked.preserveStoredActionCard, true);
assert.equal(blocked.actionCardState, 'executed');
assert.equal(blocked.cardRevision, '2');
assert.equal(blocked.isSaved, true);
assert.equal(blocked.isThreadFollowed, true);
assert.equal(blocked.unreadReplyCount, 5);
assert.equal(blocked.delegatedBy, 'assistant-1');
assert.equal(blocked.preserveStoredResolvedQuotes, true);
assert.equal(blocked.preserveStoredExternalMentionSpans, true);
assert.equal(blocked.preserveStoredAttachments, true);

// 2. bodyRevision & cardRevision precedence + edit invalidates body-coupled quotes/spans
assert.ok(compareCanonicalBodyRevision('18446744073709551615', '18446744073709551614') > 0);
const edited = mergeMessageLattice(
  {
    seq: SEQ_B,
    content: 'Old body',
    bodyRevision: '18446744073709551614',
    cardRevision: '4',
    actionCardState: 'withdrawn',
    isSaved: true,
    hasResolvedQuotes: true,
    hasExternalMentionSpans: true,
    hasReactions: true,
  },
  {
    content: 'New body',
    bodyRevision: '18446744073709551615',
    cardRevision: '3',
    actionCardState: 'prepared',
  },
);
assert.equal(edited.bodyChanged, true);
assert.equal(edited.content, 'New body');
assert.equal(edited.bodyRevision, '18446744073709551615');
assert.equal(edited.rejectedByOlderCardRevision, true);
assert.equal(edited.preserveStoredActionCard, true);
assert.equal(edited.cardRevision, '4');
assert.equal(edited.actionCardState, 'withdrawn');
assert.equal(edited.isSaved, true);
assert.equal(edited.preserveStoredReactions, true);
assert.equal(edited.preserveStoredResolvedQuotes, false);
assert.equal(edited.preserveStoredExternalMentionSpans, false);

// 3. Segment algebra, coverage, gap planner & whole-window diff with bigint > 2^53
const seg1 = evaluateMessageWindowSegment({
  direction: 'before',
  coveredAfterSeq: SEQ_A - 1n,
  coveredThroughSeq: SEQ_B,
  completeThroughLatest: false,
  historyLimited: false,
});
assert.ok(seg1);
assert.equal(seg1.lowSeq, SEQ_A);
assert.equal(seg1.highSeq, SEQ_B);

const coalesced = mergeSyncSegments([seg1], {
  lowSeq: SEQ_B + 1n,
  highSeq: SEQ_HIGH,
  reachesOldest: false,
  headAtVerify: true,
});
assert.equal(coalesced.length, 1);
assert.equal(coalesced[0].lowSeq, SEQ_A);
assert.equal(coalesced[0].highSeq, SEQ_HIGH);

const summary = deriveScopeCoverageSummary({
  segments: coalesced,
  localCanonicalCount: 2,
  localPreviewCount: 0,
  historyLimited: false,
});
assert.equal(summary.lowestCoveredSeq, SEQ_A);
assert.equal(summary.highestCoveredSeq, SEQ_HIGH);

const plan = planScopeGapFetch({
  segments: [
    { lowSeq: SEQ_A, highSeq: SEQ_B, reachesOldest: false, headAtVerify: false },
    { lowSeq: SEQ_HIGH, highSeq: SEQ_MAX, reachesOldest: false, headAtVerify: true },
  ],
  request: { kind: 'older', oldestLoadedSeq: SEQ_HIGH },
});
assert.equal(plan.kind, 'fetch_before');
assert.equal(plan.beforeSeq, SEQ_HIGH);
assert.equal(plan.targetStopSeq, SEQ_B);

const replacement = evaluateWholeWindowReplacement(
  [{ id: 'm1', seq: SEQ_A, content: 'one', bodyRevision: '1' }],
  [
    { id: 'm1', seq: SEQ_A, content: 'one', bodyRevision: '1' },
    { id: 'm2', seq: SEQ_B, content: 'two', bodyRevision: '1' },
  ],
  {
    direction: 'latest',
    coveredAfterSeq: SEQ_A - 1n,
    coveredThroughSeq: SEQ_B,
    completeThroughLatest: true,
    historyLimited: false,
  },
);
assert.equal(replacement.diffKind, 'appended');
assert.equal(replacement.resultingWindow[1].seq, SEQ_B);

// 4. Loading arbiter, cascade scope eviction & inbox preview extraction
const loading = resolveThreadUnifiedLoadingState({
  unifiedMessageStoreEnabled: true,
  silentFirstFrameCalibration: false,
  originLoading: true,
  replySkeletonLoading: true,
  olderLoading: true,
  newerLoading: true,
});
assert.equal(loading.visibleLoadingPlaceholderCount, 1);
assert.equal(loading.activeSlot, 'reply_skeleton');

const evicted = reconcileVisibleScopes(
  'srv-b',
  [
    { serverId: 'srv-a', scopeKind: 'channel', scopeId: 'ch-a' },
    { serverId: 'srv-b', scopeKind: 'channel', scopeId: 'ch-revoked' },
    { serverId: 'srv-b', scopeKind: 'thread', scopeId: 'th-child', parentScopeId: 'ch-revoked' },
  ],
  [],
);
assert.equal(evicted.length, 2);
assert.equal(staleThreadPreviewScopeIdToDelete('old-th', 'new-th'), 'old-th');

const tsMs = parseIso8601EpochMillisOrNull('2026-12-07T19:30:00.500Z');
assert.equal(typeof tsMs, 'bigint');
const previews = extractInboxPreviewCandidates(
  {
    isThreadRow: false,
    isChannelOrDmRow: true,
    channelId: 'ch-1',
    channelScopeKind: 'channel',
    lastMessageId: 'm-99',
    lastMessagePreview: 'preview text',
    lastMessageBodyRevision: '42',
  },
  tsMs,
);
assert.equal(previews.length, 1);
assert.equal(previews[0].preview.writtenAtMs, tsMs);
assert.equal(previews[0].preview.bodyRevision, '42');

console.log('CONSUMER_SMOKE_OK');
`;

    fs.writeFileSync(path.join(tmpDir, 'consumer-smoke.mjs'), smokeMjs);
    try {
      const out = execFileSync(process.execPath, [path.join(tmpDir, 'consumer-smoke.mjs')], {
        cwd: tmpDir,
        stdio: 'pipe',
        encoding: 'utf8',
      }).trim();
      if (out !== 'CONSUMER_SMOKE_OK') {
        throw new Error(`Unexpected Node consumer smoke output: '${out}'`);
      }
    } catch (err) {
      throw new Error(
        `Node.js ESM consumer runtime smoke failed:\n${err.stdout ?? ''}\n${err.stderr ?? ''}\n${err.message ?? ''}`.trim(),
      );
    }
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  const shortSha = getGitShaShort();
  const fullSha = getGitShaFull();
  const version = args.version ?? `0.1.0-dev.${shortSha}`;
  validateSemver(version);

  if (!fs.existsSync(path.join(args.distDir, ENTRY_MODULE))) {
    throw new Error(
      `Missing '${ENTRY_MODULE}' in '${args.distDir}'. Run ':message-sync-core:jsBrowserProductionLibraryDistribution' first.`,
    );
  }
  if (!fs.existsSync(path.join(args.distDir, ENTRY_DTS))) {
    throw new Error(`Missing '${ENTRY_DTS}' in '${args.distDir}'.`);
  }

  const { ts, tscBinPath } = await loadTypeScript(args.tsDir);

  // Self-test AST detector first so it can never silently fail-open.
  selfTestTopLevelAwaitDetector(ts);

  const reachableMjs = collectReachableMjsFiles(ts, args.distDir, ENTRY_MODULE);

  // Recreate clean output directory
  fs.rmSync(args.outDir, { recursive: true, force: true });
  const pkgDir = path.join(args.outDir, 'package');
  fs.mkdirSync(pkgDir, { recursive: true });

  const shippedFiles = new Set(['index.mjs', 'index.d.mts', 'README.md', 'LICENSE']);

  for (const relMjs of reachableMjs) {
    fs.copyFileSync(path.join(args.distDir, relMjs), path.join(pkgDir, relMjs));
    shippedFiles.add(relMjs);
    const mapFile = `${relMjs}.map`;
    if (fs.existsSync(path.join(args.distDir, mapFile))) {
      fs.copyFileSync(path.join(args.distDir, mapFile), path.join(pkgDir, mapFile));
      shippedFiles.add(mapFile);
    }
  }
  fs.copyFileSync(path.join(args.distDir, ENTRY_DTS), path.join(pkgDir, 'index.d.mts'));

  fs.writeFileSync(path.join(pkgDir, 'index.mjs'), `export * from './${ENTRY_MODULE}';\n`);
  fs.writeFileSync(path.join(pkgDir, 'README.md'), buildPackageReadme(version, fullSha));
  // This module is Apache-2.0 (artin, #wg-opensource:43ea53d4), unlike the repo's FSL-1.1-ALv2.
  fs.copyFileSync(path.join(REPO_ROOT, MODULE_LICENSE_PATH), path.join(pkgDir, 'LICENSE'));

  const pkgJson = {
    name: PACKAGE_NAME,
    version,
    description:
      'Pure ESM message sync core rules (Version-First Merge Lattice, segment/gap algebra, window replacement diff, loading arbiter, cascade scope eviction, inbox preview extraction) compiled from Kotlin Multiplatform.',
    type: 'module',
    sideEffects: false,
    types: './index.d.mts',
    exports: {
      '.': {
        types: './index.d.mts',
        import: './index.mjs',
      },
    },
    files: [...shippedFiles].sort(),
    engines: {
      node: '>=20',
    },
    license: 'Apache-2.0',
    repository: {
      type: 'git',
      url: 'https://github.com/botiverse/mobile.git',
      directory: 'compose/message-sync-core',
    },
    raftSyncCore: {
      sourceCommit: fullSha,
      kotlinJsTarget: 'es2015',
      longAsBigInt: true,
    },
  };
  fs.writeFileSync(path.join(pkgDir, 'package.json'), JSON.stringify(pkgJson, null, 2) + '\n');

  // Gate 1: Strict AST zero top-level await check on EVERY .mjs file in assembled package
  const allPackagedMjs = [...shippedFiles].filter((f) => f.endsWith('.mjs')).sort();
  for (const rel of allPackagedMjs) {
    const src = fs.readFileSync(path.join(pkgDir, rel), 'utf8');
    const tlaHits = findTopLevelAwaits(ts, rel, src);
    if (tlaHits.length > 0) {
      const details = tlaHits.map((h) => `${rel}:${h.line}:${h.column} (${h.kind})`).join(', ');
      throw new Error(`GATE FAILED (Remy Gate #1 — zero top-level await): found top-level await at ${details}`);
    }
  }

  // Gate 2a: Pure ESM package.json contract
  assertPureEsmPackageContract(pkgDir);

  // Pack reproducible .tgz via npm pack
  const packStdout = execFileSync(
    'npm',
    ['pack', '--json', '--pack-destination', args.outDir],
    {
      cwd: pkgDir,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'pipe'],
    },
  );
  const packInfo = JSON.parse(packStdout);
  const tgzName = packInfo[0]?.filename;
  if (!tgzName) {
    throw new Error(`npm pack did not report a tarball filename: ${packStdout}`);
  }
  const tgzPath = path.join(args.outDir, tgzName);
  const tgzBuf = fs.readFileSync(tgzPath);
  const tgzSha256 = createHash('sha256').update(tgzBuf).digest('hex');

  // Gate 2b: Strict TypeScript consumer check + Node.js runtime verification from unpacked .tgz
  runConsumerVerification(tgzPath, tscBinPath);

  // Measure sizes (raw, gzip -9, brotli -11)
  const fileMetrics = {};
  const mjsBuffers = [];
  for (const rel of allPackagedMjs) {
    const buf = fs.readFileSync(path.join(pkgDir, rel));
    mjsBuffers.push(buf);
    fileMetrics[rel] = measureBuffer(buf);
  }
  const dtsBuf = fs.readFileSync(path.join(pkgDir, 'index.d.mts'));
  fileMetrics['index.d.mts'] = measureBuffer(dtsBuf);

  const combinedMjsBuf = Buffer.concat(mjsBuffers);
  const combinedMjsMetrics = measureBuffer(combinedMjsBuf);

  const metrics = {
    packageName: PACKAGE_NAME,
    version,
    sourceCommit: fullSha,
    typescriptVersion: ts.version,
    tarballFile: tgzName,
    tarballBytes: tgzBuf.length,
    tarballSha256: tgzSha256,
    gates: {
      zeroTopLevelAwaitAst: 'PASS',
      topLevelAwaitSelfTest: 'PASS',
      pureEsmPackageContract: 'PASS',
      tscStrictConsumerCheck: 'PASS',
      nodeRuntimeSmokeBigInt: 'PASS',
    },
    mjsFilesChecked: allPackagedMjs,
    combinedMjs: combinedMjsMetrics,
    files: fileMetrics,
  };
  fs.writeFileSync(path.join(args.outDir, 'package-metrics.json'), JSON.stringify(metrics, null, 2) + '\n');

  console.log(`\n=== ${PACKAGE_NAME}@${version} Assembly & Verification ===`);
  console.log(`Source commit : ${fullSha}`);
  console.log(`TypeScript    : ${ts.version}`);
  console.log(`Tarball       : ${tgzPath} (${tgzBuf.length} B / ${formatKiB(tgzBuf.length)})`);
  console.log(`SHA-256       : ${tgzSha256}`);
  console.log('');
  console.log('Gates:');
  console.log(`  [PASS] Zero top-level await AST check (${allPackagedMjs.length} .mjs files + negative self-tests)`);
  console.log('  [PASS] Pure ESM package.json contract ("type":"module", "sideEffects":false, ESM-only exports)');
  console.log('  [PASS] Strict tsc --noEmit consumer smoke test (NodeNext, skipLibCheck=false)');
  console.log('  [PASS] Node.js ESM consumer runtime smoke test (bigint > 2^53 + mergeMessageLattice + all modules)');
  console.log('');
  console.log('Sizes (raw / gzip -9 / brotli -11):');
  for (const [name, m] of Object.entries(fileMetrics)) {
    console.log(
      `  ${name.padEnd(32)} ${String(m.rawBytes).padStart(8)} B (${formatKiB(m.rawBytes).padStart(10)}) | gzip -9: ${String(m.gzipBytes).padStart(7)} B (${formatKiB(m.gzipBytes).padStart(9)}) | brotli: ${String(m.brotliBytes).padStart(7)} B (${formatKiB(m.brotliBytes).padStart(9)})`,
    );
  }
  console.log(
    `  ${'TOTAL (.mjs combined)'.padEnd(32)} ${String(combinedMjsMetrics.rawBytes).padStart(8)} B (${formatKiB(combinedMjsMetrics.rawBytes).padStart(10)}) | gzip -9: ${String(combinedMjsMetrics.gzipBytes).padStart(7)} B (${formatKiB(combinedMjsMetrics.gzipBytes).padStart(9)}) | brotli: ${String(combinedMjsMetrics.brotliBytes).padStart(7)} B (${formatKiB(combinedMjsMetrics.brotliBytes).padStart(9)})`,
  );
}

main().catch((err) => {
  console.error(`\n[ERROR] ${err?.stack ?? err}`);
  process.exit(1);
});
