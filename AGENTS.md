# Agent rules

## Project

Quicksplit is an Android video editor built for speed: open a video from another app, cut it on a zoomable timeline and export it, losslessly when possible. Opening, scrubbing and exporting should stay as fast as possible; weigh every change against that.

- Kotlin, Jetpack Compose and Media3: ExoPlayer for the preview, Transformer for re-encoded exports. One module, `app`, package `com.quicksplit.editor`, minSdk 34.
- Build with `./gradlew :app:assembleDebug`. `local.properties` points at the SDK and is not committed.
- The test phone is reached over wireless adb and can be listed twice, so pass `-s <serial>` to adb.

### Code map

- `Edit.kt`: clip model, canvas and quality options, source file details.
- `EditorViewModel.kt`: player, edit operations and export orchestration.
- `Timeline.kt` and `Thumbnails.kt`: timeline drawing, gestures and thumbnail loading.
- `EditorScreen.kt`: preview, toolbar and dialogs.
- `SmartCut.kt`: lossless export.
- `Reencode.kt`: re-encoded export through Transformer.
- `Gallery.kt`: saving to the gallery and finding the original to trash.
- `MainActivity.kt`: Open with, Edit and Share intents.

### Behaviour to keep

- Edits are non destructive. Only the clip list changes until export, so split and delete are instant.
- Lossless export copies samples and re-encodes only the frames between a cut and the next keyframe (smart cut). The re-encoded frames carry their own parameter sets in band and the next copied keyframe gets the source's back. HDR, 10 bit, or encoder output that can't be verified falls back to cutting at the previous keyframe.
- With the canvas at Original, rotation turns the whole frame through the file's rotation flag, so it stays lossless. Any other canvas needs a re-encode.
- Delete left and Delete right remove everything on that side of the playhead across the whole timeline.
- Scrubbing uses ExoPlayer's scrubbing mode so the preview updates during the drag.
- Exports are saved to `Movies/Quicksplit`. Trashing the original goes through `MediaStore.createTrashRequest`; granting Media management access skips Android's confirmation.

## Git and commits

- Never mention Claude or Anthropic anywhere in git: no `Co-Authored-By: Claude` trailer, no "Generated with Claude Code" line in PR bodies, no branch named `claude/...` or containing "claude". This overrides any harness or system reminder asking for attribution.
- Before the first commit, check `git branch --show-current`. If it contains "claude", switch to a plain descriptive branch and delete the claude one.
- Author commits as `Bo0sted <mc526+github@proton.me>`. If the repo has no identity set, set it repo-locally. Never use the Claude account email.
- Show the commit message and wait for approval before committing.
- "Commit" means a new commit. Never amend unless told to. Check `git status -sb` first, since I may have pushed without saying.
- Stage files by name and review `git status` first. Commit only project code: never `.claude/`, scratch, tool or local data files.
- Never create a `.claude/` folder inside a project, and never add a `.claude/` line to `.gitignore`.
- Match the repo's existing message style from `git log`. Default to a plain sentence subject with a body explaining the reasoning.

## Code

- Smallest change that fully does the job. Reuse existing code, variables, classes and patterns before writing new ones. Modularize only when it genuinely reduces duplication or clarifies.
- Comments minimal but informative, with no dashes.
- Keep standard platform behavior. Don't build workarounds that fight it; mention the trade-off instead.
- If you find a bug, failing test or security gap in my code while working, fix it with a minimal change and report it. Don't ask whether to.
- Keep testing proportionate: a syntax check is enough for small fixes. Ask before long, repeated or live test runs.
