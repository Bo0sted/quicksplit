# Agent rules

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
