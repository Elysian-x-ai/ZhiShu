# ZhiShu Frontend Redesign

## Context

ZhiShu is an enterprise RAG workspace with two equally important audiences:
knowledge workers who chat with internal knowledge and administrators who
operate the knowledge, model, usage, and account systems. The current Vue 3
frontend is functional but still exposes many starter-template surfaces: an
empty global header area, template tabs and theme controls, a flat menu, and
technical or development copy in production flows. The first redesign should
make the product feel like one coherent knowledge workspace without changing
backend APIs or authentication behavior.

## Goals

- Give chat and knowledge retrieval a first-class, full-height workspace.
- Make administrator workflows dense but scannable, with clear grouping and
  progressive disclosure for technical settings.
- Remove unused template chrome, development hints, placeholder copy, and
  duplicate controls while preserving real capabilities.
- Establish a reusable visual system that works in light, dark, desktop, and
  narrow mobile layouts.
- Refresh the product identity with a new short name and a reusable logo mark,
  while keeping legacy PaiSmart identifiers only as repository and package compatibility labels.

## Brand Direction

The working product name is **知枢** (`ZhiShu` in Latin text). It communicates a
knowledge hub with a clear operational center, is short in Chinese UI labels,
and does not constrain the product to a single model provider. The repository,
package name, API paths, and existing route names remain unchanged in this
phase; the new name is a presentation-layer identity only.

The logo is a compact geometric mark formed from two connected document/chat
panels around a central node, paired with the `知枢` wordmark and the small
`ZHISHU WORKSPACE` subtitle where space permits. It will be implemented as a
local SVG component or asset rather than text glyphs, with light and dark
variants and a square mark for the favicon and collapsed sider. The mark must
remain legible at 20px and 32px. Avoid gradients, decorative blobs, and emoji.

## Application Shell

`BaseLayout` will keep the existing layout framework and auth-aware route
filtering, but its visual composition changes:

- A compact top bar contains the brand, current page context, global search,
  theme switch, and account menu.
- The sidebar contains grouped sections: `工作区` (聊天、知识库), `账户`
  (个人中心、充值), and `管理` (聊天记录、用户、组织、模型、用量、邀请码、
  充值管理). Existing route names, roles, and route-home behavior remain
  compatible.
- Template tabs, footer, layout-debug drawer, and full-screen watermark controls
  are removed from the default user surface. The theme store stays available
  for dark-mode state and design tokens, but template-only settings are no
  longer exposed as product controls.
- Business-page tools such as chat date filtering render inside their page
  toolbar instead of teleporting into `header-extra`.

The shell uses a neutral canvas, white or near-black surfaces, deep indigo for
primary actions, teal for healthy/active states, and restrained amber/red for
warnings. Spacing follows an 8px rhythm; controls have stable dimensions and
visible keyboard focus states. Motion is limited to 150-250ms transitions and
respects `prefers-reduced-motion`.

## User Workspaces

### Chat

The chat route becomes a full-height workspace. The conversation rail owns new,
active, archived, and date-filter actions. The main column owns the message
stream, reference preview, connection state, upload affordance, and composer.
Repeated shortcut text, template empty-state prose, and unrelated global
controls are removed. Existing WebSocket behavior, markdown rendering,
references, and conversation APIs are preserved.

### Knowledge Base

Keep upload, search, preview, delete, and indexing actions. Reorder the page
around an upload/search toolbar, a clear document-status list, and a details
drawer. Move `topK`, token estimates, and implementation notes into an
advanced section or status detail so normal users see outcome-oriented copy.

## Administrator Workspaces

Keep all existing admin capabilities, but apply a shared page frame with a
title, short purpose line, primary action, filters, and content region.
Usage monitoring separates summary, limits, alerts, and rankings visually.
Model-provider configuration preserves masked keys and connection tests while
grouping provider details behind intentional disclosure. Tables use responsive
column settings and avoid nested cards on small screens.

## Cleanup Scope

- Remove or hide unused `frontend/src/sockert.js` from the product package.
- Remove empty WeChat binding and fake verification entry points until their
  backend flows exist.
- Replace empty agreement buttons and registration development hints with
  valid product copy or remove the surfaces.
- Remove stale copyright text and production `console.log` statements after
  checking each call site.
- Keep API services, route authorization, and persistent data behavior intact.

## Technical Boundaries

Changes are frontend-only in this phase. Prefer existing Vue, Naive UI,
UnoCSS, Iconify, Pinia, and route-generation patterns. Add no new UI library.
Introduce a small set of shared brand and layout components only where they
remove repeated shell markup. Do not rename backend endpoints, package
metadata, or repository identifiers during the visual rename.

## Validation

Start the Vite dev server and inspect `/chat`, `/knowledge-base`, login/register,
and representative admin pages in a real browser at desktop and 375px-wide
mobile viewports. Check network responses and console output for regressions.
Run `pnpm typecheck`, `pnpm lint`, and `pnpm build` from `frontend`. Run the
Impeccable mechanical detector against changed UI targets and resolve all
actionable findings. Commit the redesign in focused changes after validation.

## Rollout Order

1. Add the brand assets and shared visual tokens.
2. Replace the application shell and grouped navigation.
3. Upgrade chat and knowledge-base workspaces.
4. Apply the shared frame to administrator pages.
5. Remove confirmed dead surfaces and development-only output.
6. Validate, review screenshots, and commit.
