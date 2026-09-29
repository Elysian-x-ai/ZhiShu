# ZhiShu Frontend Redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rebuild the ZhiShu frontend as a coherent dual-audience knowledge workspace, including the 知枢 / ZhiShu presentation identity, a quieter application shell, focused user workspaces, and a scannable administrator experience.

**Architecture:** Keep the existing Vue 3, Naive UI, UnoCSS, Pinia, Iconify, and generated-route architecture. Add a small shared brand component and shared page-frame styles, then update the shell and existing views in place so APIs, route names, auth roles, and persistence remain stable.

**Tech Stack:** Vue 3 Composition API, TypeScript, Naive UI, UnoCSS, Iconify, Vite, Pinia, Playwright, pnpm.

**Spec:** `docs/superpowers/specs/2026-09-28-zhishu-frontend-redesign-design.md`

## Global Constraints

- Frontend-only changes; do not rename backend endpoints, package metadata, repository identifiers, route names, or auth roles.
- Use existing Vue, Naive UI, UnoCSS, Iconify, Pinia, and route-generation patterns; add no new UI library.
- Product presentation name is `知枢` with `ZHISHU WORKSPACE` as the optional Latin subtitle; keep legacy PaiSmart identifiers only for repository/package compatibility.
- Avoid gradients, decorative blobs, emoji icons, nested cards, and exposed template/debug settings.
- Support light/dark themes, keyboard focus, `prefers-reduced-motion`, 375px mobile, and desktop layouts.
- Keep real chat WebSocket behavior, markdown, references, upload, search, preview, admin configuration, and masked secrets intact.

## Review Focus

- A collapsed sidebar and 375px viewport must keep the new mark, menu controls, and chat composer usable without horizontal overflow. Test in the shell and chat browser pass.
- Non-admin users must not see admin groups or routes after menu regrouping. Test with an authenticated non-admin session or route-store fixture.
- Removing the template drawer, tabs, and footer must not remove dark-mode switching or account actions. Test the shell in light and dark modes.
- Moving chat date filtering out of `header-extra` must preserve filtering behavior and avoid teleporting into a missing DOM target. Test active/archived/date controls on `/chat`.
- Login/register cleanup must not break invite-code registration or password login. Test `/login`, `/login/register`, form validation, and successful request wiring with the existing backend.

### Task 1: Brand Assets and Shared Visual Tokens

**Files:**
- Modify: `frontend/src/assets/svg-icon/logo.svg`
- Modify: `frontend/public/favicon.svg`
- Modify: `frontend/src/components/common/system-logo.vue`
- Modify: `frontend/src/layouts/modules/global-logo/index.vue`
- Modify: `frontend/src/locales/langs/zh-cn.ts`
- Modify: `frontend/src/locales/langs/en-us.ts`
- Modify: `frontend/src/theme/settings.ts`
- Modify: `frontend/src/styles/css/global.css`

**Interfaces:**
- Produces the `SystemLogo` and `GlobalLogo` visual contract consumed by the app shell, login, loading screen, and collapsed sidebar.
- Keeps `system.title` as the localized display-name key, changing its values to `知枢` and `ZhiShu` while retaining existing route and package identifiers.

- [ ] **Step 1: Replace the current placeholder logo SVG** with a two-panel/central-node mark that uses `currentColor`, stays legible at 20px and 32px, and has no gradients or text baked into the SVG.
- [ ] **Step 2: Update `SystemLogo` and `GlobalLogo`** to support mark-only and mark-plus-wordmark variants, including the `ZHISHU WORKSPACE` subtitle only when the available width permits.
- [ ] **Step 3: Replace the favicon asset and localized system title** with the new mark and `知枢`/`ZhiShu` labels; update loading-screen references through the existing raw SVG import without changing the loader API.
- [ ] **Step 4: Set shared theme tokens** for the neutral canvas, indigo primary, teal status, surface borders, and dark-mode equivalents in `theme/settings.ts` and global CSS variables.
- [ ] **Step 5: Run `cd frontend && pnpm typecheck`** and verify the logo renders in the loading screen, login, expanded shell, and collapsed shell.
- [ ] **Step 6: Commit** with `git add frontend/src/assets frontend/public/favicon.svg frontend/src/components/common/system-logo.vue frontend/src/layouts/modules/global-logo frontend/src/locales frontend/src/theme frontend/src/styles && git commit -m "feat: establish zhishu brand system"`.

### Task 2: Product Application Shell and Navigation Groups

**Files:**
- Modify: `frontend/src/layouts/base-layout/index.vue`
- Modify: `frontend/src/layouts/modules/global-header/index.vue`
- Modify: `frontend/src/layouts/modules/global-sider/index.vue`
- Modify: `frontend/src/layouts/modules/global-menu/modules/vertical-menu.vue`
- Modify: `frontend/src/layouts/modules/global-footer/index.vue`
- Modify: `frontend/src/layouts/modules/theme-drawer/index.vue`
- Modify: `frontend/src/theme/settings.ts`
- Modify: `frontend/src/router/elegant/routes.ts`
- Modify: `frontend/src/locales/langs/zh-cn.ts`
- Modify: `frontend/src/locales/langs/en-us.ts`
- Create: `frontend/src/layouts/modules/global-header/components/page-context.vue`

**Interfaces:**
- `PageContext` accepts `title?: string` and `icon?: string` props and renders the compact header context; the header supplies values from the active route.
- `routeStore.menus` remains the source of menu options; grouping is expressed through route metadata or a shell-level menu transform without changing route names or role filters.

- [ ] **Step 1: Add a focused page-context component** that reads the current route and renders a title plus optional icon with accessible text.
- [ ] **Step 2: Replace the global header composition** with brand/page context on the left and search, theme, and account actions on the right; remove the empty `header-extra` dependency and hide development-only theme controls outside development.
- [ ] **Step 3: Remove default template chrome** by disabling tab/footer rendering and user-facing `ThemeDrawer` access in `BaseLayout`; keep the theme store and dark-mode switch functional.
- [ ] **Step 4: Implement grouped menu sections** for `工作区`, `账户`, and `管理`, preserving each route's existing `roles`, selected-key behavior, and mobile collapse behavior.
- [ ] **Step 5: Update sider styling** for the new surface, stable collapsed width, visible focus states, and the new logo variants; delete stale copyright markup from the footer component or make it unreachable from the base layout.
- [ ] **Step 6: Run the shell browser pass** at `/chat` and `/knowledge-base` in light/dark and 375px/1440px viewports; verify there is no horizontal scroll, the menu groups are readable, and a non-admin menu excludes admin entries.
- [ ] **Step 7: Run `cd frontend && pnpm typecheck && pnpm build`** and commit with `git commit -m "feat: redesign product application shell"`.

### Task 3: Chat Workspace Upgrade

**Files:**
- Modify: `frontend/src/views/chat/index.vue`
- Modify: `frontend/src/views/chat/modules/conversation-sidebar.vue`
- Modify: `frontend/src/views/chat/modules/chat-list.vue`
- Modify: `frontend/src/views/chat/modules/input-box.vue`
- Modify: `frontend/src/views/chat/modules/chat-message.vue`
- Modify: `frontend/src/views/chat/modules/reference-preview-page.vue`

**Interfaces:**
- Existing props, emits, stores, WebSocket handlers, and route query `preview=reference` remain unchanged.
- Date filtering is rendered by the chat page or conversation rail instead of relying on `#header-extra` teleport.

- [ ] **Step 1: Move date-filter controls** from the global header teleport into a chat-local toolbar or rail section, keeping the existing selected date and list refresh behavior.
- [ ] **Step 2: Recompose the chat route** as a full-height two-column workspace with stable rail width, mobile drawer behavior, and a main column that keeps the message list and composer visible.
- [ ] **Step 3: Simplify conversation empty states and labels** while preserving new/active/archived actions, archive behavior, and route navigation.
- [ ] **Step 4: Refine the message and composer surfaces** for readable markdown, reference affordances, connection feedback, upload state, keyboard focus, and concise placeholder copy; keep all existing send and reconnect logic.
- [ ] **Step 5: Verify the chat flow in a browser**: create/select a conversation, switch active/archived, apply date filtering, open a reference preview, resize to 375px, and confirm the composer stays reachable.
- [ ] **Step 6: Run `cd frontend && pnpm typecheck`** and commit with `git commit -m "feat: upgrade chat workspace"`.

### Task 4: Knowledge Base Workspace and Shared Page Frame

**Files:**
- Modify: `frontend/src/views/knowledge-base/index.vue`
- Modify: `frontend/src/views/knowledge-base/modules/search-dialog.vue`
- Modify: `frontend/src/views/knowledge-base/modules/upload-dialog.vue`
- Modify: `frontend/src/components/advanced/table-header-operation.vue`
- Modify: `frontend/src/components/advanced/table-column-setting.vue`
- Create: `frontend/src/components/common/page-frame.vue`
- Modify: `frontend/src/locales/langs/zh-cn.ts`
- Modify: `frontend/src/locales/langs/en-us.ts`

**Interfaces:**
- `PageFrame` accepts `title: string`, `description?: string`, `icon?: string`, and a toolbar slot; it does not own API calls or table state.
- Existing knowledge-base service calls and document table data types remain unchanged.

- [ ] **Step 1: Create `PageFrame`** with a responsive title block, optional purpose text, and toolbar slot using existing Naive UI/UnoCSS patterns.
- [ ] **Step 2: Rebuild the knowledge-base header** around upload, search, and document status, preserving upload, delete, preview, and refresh actions.
- [ ] **Step 3: Rework the document table** so status and user outcomes are prominent while token estimates, vectorization details, and slice diagnostics move to details/advanced content.
- [ ] **Step 4: Fold `topK` into an advanced search section** and remove internal implementation copy from normal search results without changing the request payload.
- [ ] **Step 5: Update the existing Playwright knowledge-base check** to assert the new title/status columns and verify the table remains usable at desktop and mobile widths.
- [ ] **Step 6: Run `cd frontend && pnpm typecheck && pnpm build`** and commit with `git commit -m "feat: clarify knowledge base workspace"`.

### Task 5: Administrator Page Consistency

**Files:**
- Modify: `frontend/src/views/chat-history/index.vue`
- Modify: `frontend/src/views/usage-monitor/index.vue`
- Modify: `frontend/src/views/model-provider/index.vue`
- Modify: `frontend/src/views/org-tag/index.vue`
- Modify: `frontend/src/views/user/index.vue`
- Modify: `frontend/src/views/invite-code/index.vue`
- Modify: `frontend/src/views/recharge-manage/index.vue`
- Modify: `frontend/src/views/personal-center/index.vue`
- Modify: `frontend/src/views/recharge/index.vue`
- Modify: `frontend/src/components/common/page-frame.vue`

**Interfaces:**
- Existing API service calls, form models, validation rules, table columns, masked keys, and admin role guards remain stable.
- Each page consumes `PageFrame` for consistent title/description/toolbar structure.

- [ ] **Step 1: Wrap chat history, user, org, invite, recharge, and personal-center pages** in `PageFrame`, removing redundant nested cards and stale helper text while keeping actions and filters.
- [ ] **Step 2: Separate usage-monitor content** into summary, limits, alerts, and rankings sections with clear status labels and responsive chart/table containers.
- [ ] **Step 3: Reorganize model-provider settings** into provider sections with masked keys, explicit test-connection actions, and concise warning copy; do not expose stored secrets.
- [ ] **Step 4: Add responsive table column behavior** for user and admin tables so narrow screens do not force a fixed 1400px layout when optional columns are hidden.
- [ ] **Step 5: Browser-check representative admin routes** with an admin session at 1440px and 375px, confirming no overflow and that destructive/configuration actions remain reachable and labeled.
- [ ] **Step 6: Run `cd frontend && pnpm typecheck && pnpm build`** and commit with `git commit -m "feat: unify administrator workspaces"`.

### Task 6: Login, Registration, and Dead Surface Cleanup

**Files:**
- Modify: `frontend/src/views/_builtin/login/index.vue`
- Modify: `frontend/src/views/_builtin/login/modules/pwd-login.vue`
- Modify: `frontend/src/views/_builtin/login/modules/register.vue`
- Modify: `frontend/src/views/_builtin/login/modules/code-login.vue`
- Modify: `frontend/src/views/_builtin/login/modules/reset-pwd.vue`
- Modify: `frontend/src/views/_builtin/login/modules/bind-wechat.vue`
- Modify: `frontend/src/constants/app.ts`
- Modify: `frontend/src/constants/invite-channel.ts`
- Modify: `frontend/src/views/_builtin/iframe-page/[url].vue`
- Modify: `frontend/src/components/custom/file-preview.vue`
- Modify: `frontend/src/views/chat/modules/chat-message.vue`
- Modify: `frontend/src/views/recharge-manage/index.vue`
- Modify: `frontend/src/service/request/index.ts`
- Delete or relocate: `frontend/src/sockert.js`

**Interfaces:**
- Password login and invite-code registration keep their existing form contracts and request functions.
- Unimplemented code-login/reset-password/WeChat-binding entries are hidden or removed only after confirming no route or API consumer depends on them.

- [ ] **Step 1: Replace the login/register product copy** with 知枢 identity, remove empty agreement buttons or wire them only if real destinations exist, and remove the QR placeholder/development instructions.
- [ ] **Step 2: Hide or remove fake verification and empty WeChat binding entries** from the login module map and route navigation while preserving password login and invite-code registration.
- [ ] **Step 3: Confirm `sockert.js` and iframe-page usage** with repository search, then delete or relocate only unused demo code; do not remove live iframe consumers.
- [ ] **Step 4: Remove or gate production `console.log` calls** in the listed files behind development checks while keeping actionable error messages and warning logs.
- [ ] **Step 5: Run browser checks for `/login`, `/login/register`, and password validation** plus `rg` checks for stale PaiSmart/placeholder/development copy in user-facing views.
- [ ] **Step 6: Run `cd frontend && pnpm typecheck && pnpm lint && pnpm build`** and commit with `git commit -m "chore: remove stale frontend surfaces"`.

### Task 7: Cross-Viewport Verification and Final Review

**Files:**
- Modify: `frontend/playwright-kb-column.spec.ts` if selectors changed.
- Modify: any changed UI files required by verification findings.

- [ ] **Step 1: Start the frontend dev server** with `cd frontend && pnpm dev` and record the actual URL/port.
- [ ] **Step 2: Use Playwright/browser inspection** for `/chat`, `/knowledge-base`, `/login`, `/login/register`, `/personal-center`, `/usage-monitor`, and `/model-provider` at 1440px and 375px; inspect console output and network failures.
- [ ] **Step 3: Run `cd frontend && pnpm typecheck && pnpm lint && pnpm build`** and resolve all failures.
- [ ] **Step 4: Run `node /Users/hank/.codex/skills/impeccable/scripts/detect.mjs --json` against every changed Vue/CSS target and fix actionable findings.
- [ ] **Step 5: Review `git diff`, verify no secrets/generated artifacts are staged, then commit the final verification fixes with `git commit -m "chore: verify frontend redesign"`.
- [ ] **Step 6: Push `main` to `origin` and report the GitHub URL, commits, validation commands, and any environment-dependent checks that could not run.
