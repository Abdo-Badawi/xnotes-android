# Documentation Map and Status

Status: **Verified inventory** of docs present in the repo.

## Current, maintained documentation

These are the authoritative descriptions of the current implementation:

- `docs/architecture/README.md`
- `docs/architecture/app-shell-and-editors.md`
- `docs/architecture/paged-canvas-and-pdf.md`
- `docs/architecture/ink-and-input.md`
- `docs/architecture/infinite-canvas.md`
- `docs/architecture/tools-toolbar-geometry.md`
- `docs/architecture/text-templates-media.md`
- `docs/architecture/settings-and-persistence.md`
- `docs/architecture/performance-and-memory.md`
- `docs/development/build-test-and-debug.md`
- `docs/development/documentation-map.md`
- `docs/development/where-to-change-what.md`
- `docs/development/known-issues-and-risks.md`
- root `AGENTS.md` (short session guide and links)

Update the matching document when an architectural decision or major implementation changes. Keep
verified facts separate from open questions.

## Historical / handoff material

Do not treat these as current architecture. They describe earlier phases, branches, audits or
planning. Use them for context only, and prefer current source plus `docs/architecture/`.

- `PROJECT_STATE.md` — phase handoff from earlier branches; branch/status lines are stale.
- `docs/phase-0-audit.md` — compatibility/performance audit.
- `docs/phase-1-input-latency.md` — input-latency phase report; includes F1 open issue discussion.
- `docs/phase0,1-implementations.md` — implementation notes for phases 0/1.
- `docs/phase-2-stroke-quality-audit.md`, `docs/phase-2-implementations.md` — stroke-quality phase.
- `docs/phase-3-pdf-rendering-audit.md`, `docs/PHASE_3_HIGH_PRIORITY_FIXES.md` — PDF-rendering
  audits/plans.
- `docs/front-buffer-corruption-investigation.md`,
  `docs/front-buffer-low-latency-fixes.md` — front-buffer investigations.
- `docs/ink-pixel-grid.md` — earlier ink-grid notes.
- `writing&performance_edits.txt`, `phase-3-medium-priority.diff` — local/untracked planning
  artifacts (not committed documentation).
- `calc.md`, `clear-writings.md`, `customInputEdits.md`, `shortToolbareditor.md`,
  `toolbar changes.md` — feature notes from earlier work; verify against code.

## Updating documentation

When architecture changes:

1. Update `docs/architecture/*` (the affected subsystem).
2. Update `docs/development/where-to-change-what.md` if the change alters where future work goes.
3. Update `docs/development/known-issues-and-risks.md` only for verified current constraints, or
   label the claim historical/unverified.
4. Update root `AGENTS.md` if the change alters commands, hard constraints or session workflow.
5. Do not "fix" historical documents to look current; mark them historical or leave them as history.
