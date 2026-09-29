# Task 3 Report: Chat Workspace Upgrade

## Status

Implemented and committed as `feat: upgrade chat workspace`.

## Changes

- Moved the chat date range picker from the global `#header-extra` teleport into the conversation rail. The selected range still produces the existing `start_date` and `end_date` message-list request parameters.
- Recomposed `/chat` as a full-height workspace with a stable conversation rail, a main header, a message column, and a composer that remains anchored at the bottom.
- Added mobile drawer behavior: the rail starts closed on mobile, closes after selecting or creating a conversation, and can be reopened from the main header.
- Simplified conversation headings and empty states while retaining active/archived tabs, new conversation, archive/unarchive, session selection, and route behavior.
- Refined message and composer surfaces for narrower screens, markdown wrapping, code block overflow, keyboard focus, connection feedback, rate-limit feedback, and shorter input copy.
- Added responsive reference-preview page framing while preserving the `preview=reference` route query and storage/API loading behavior.
- Preserved the existing Pinia store, WebSocket event handling, markdown/reference processing, feedback, upload-related shared behavior, reconnect flow, and API endpoints.

## Verification

- `cd frontend && pnpm typecheck` passed.
- `cd frontend && pnpm build` passed.
- `git diff --check` passed.
- Targeted ESLint could not run because the existing install is missing `prettier-plugin-jsdoc`.
- Browser verification could not run from this subagent session because the Codex in-app browser does not support opening visible tabs in a subagent thread. The Vite server was started successfully at `http://127.0.0.1:9527/` before being stopped.

## Review Fixes

- Replaced the composer edge gradient with a solid surface strip to comply with the global no-gradient constraint.
- Added reduced-motion overrides for the connection pulse, composer transitions, sidebar/session-list transitions, and reference-link color transition.
- Re-ran `cd frontend && pnpm typecheck`, `cd frontend && pnpm build`, and `git diff --check` after the fixes.

## Concerns

- The browser flow should be exercised in the parent session or a normal desktop task with an authenticated backend, especially active/archived switching, date filtering, reference preview, and the 375px drawer/composer layout.
