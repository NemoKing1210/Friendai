---
name: delegating-work
description: Use when a Friendai task splits into independent parts that can run in parallel, or when deciding whether to spawn subagents at all.
---

# Delegating work

`AGENTS.md` "Working with subagents" states the rules. This skill is the split, the brief and the integration.

## When to delegate

Delegate when the task splits into two or more independent parts: separate modules or files, parallel searches, comparing options, review passes. Launch them in parallel in one step, not one after another.

Do not delegate dependent steps, tiny tasks, or design decisions that need one continuous context. If the brief would be longer than the work, do it yourself.

## Split by ownership

- Each child owns a set of files, a module or one review dimension. Two children never write the same file.
- If two pieces must touch one file, run them one after the other or keep that file in the main session.
- Fix the contract first: write the interface, shared types and file layout before launching children. Children fill in only their own files.
- Read-only work (searches, call-path tracing, log reading, independent reviews) changes nothing and may overlap with writers.
- Keep design in the main session.

## Brief template

A child does not see the conversation. Make each brief self-contained:

- **Goal** and why it matters, in one or two sentences.
- **Paths** to read and, for writers, the exact files it may change.
- **Constraints**: the relevant `AGENTS.md` rules (layer boundaries, threading, English only except `ru_ru.json`, no commits unless asked, no `Co-Authored-By` attribution) and what is out of scope. State the standing rules explicitly: never run destructive git commands (`checkout --`, `restore`, `reset --hard`, `stash`, `clean`), never touch another session's dirty/untracked files, never commit `docs/` (git-ignored specs, plans and reports), never change `AGENTS.md` rules or add dependencies/schema redesigns without the maintainer's decision — report a blocker or a false premise instead of guessing.
- **Build discipline** for a writer: one Gradle invocation per batch of edits, one filtered test invocation, one filtered GameTest boot, formatting with `spotlessApply -PspotlessFiles=<your files>` (never bare), and the final `assemble verifyModArtifact` — never a per-edit loop (see [`testing-workflow`](../testing-workflow/SKILL.md)).
- **Result format**: for example, "reply with a summary under 200 words plus a `path:line` list"; for a writer include files changed, exact test commands with real results, blockers and foreign changes noticed.
- **Done when**: a checkable criterion (a test passes, a symbol is found, a list is complete).

A worker that takes one `TODO.md` item uses [`worker-brief.md`](../executing-todo-items/worker-brief.md): it carries the one-item-per-run rule and the build discipline without restating them by hand.

## Isolation

- Writers own disjoint files. Prefer a separate branch or worktree when the tool offers it.
- Only one agent runs `./gradlew` in a checkout at a time: parallel builds fight over the Gradle lock and the shared `run/` directory. Give builders their own worktree, or run the build yourself after integrating.
- Worktree recipe for a parallel writer:

  ```bash
  git worktree add ../Friendai-<task> -b <type>/<slug> main
  cd ../Friendai-<task>
  JAVA_HOME="<jdk-25>" ./gradlew test --tests 'dev.friendai.<package>.*'
  ```

  Commit and push from the worktree, then `git worktree remove ../Friendai-<task>` after it merges. `git worktree list` shows which worktree owns which branch; never remove or rewrite another session's worktree.
- Never hand a child an expensive model. A child does bounded mechanical work; if a piece seems to need an expensive model, split it smaller or do it yourself.

## Integrate

- Subagent reports are claims, not proof. Read the diff yourself, file by file, as if reviewing someone else's change.
- Resolve conflicting edits yourself; do not ask a subagent to settle a conflict between subagents.
- Run `./gradlew assemble verifyModArtifact` plus the covering test group in the main session, and never pass a child's report on as your own verification. Also check that the commit or worktree contains only the child's own files, that `docs/` was not committed, that the version bump/CHANGELOG/locale/doc updates the change requires are present, and that `test-builds/friendai-<version>.jar` is refreshed when the shipped jar changed.
- The parent owns the final report: real test counts and GameTest lines, version and jar path, what could not be verified (real provider, microphone, GUI) and foreign dirty files left alone.

## Adapter notes

- **Claude Code**: tool `Agent` (formerly `Task`). Custom agents in `.claude/agents/*.md` with YAML frontmatter (`name`, `description`, `tools`, `model`; `isolation: worktree` for an isolated checkout). Project agents: `explorer` (read-only research), `implementer` (bounded change in a worktree, no commits), `reviewer` (diff review), `auditor` (one area of an `auditing-codebase` pass), `logs-analyst` (`analyzing-logs`), `locale-sync`, `gametest-writer`, `ci-triage`, `todo-worker` (one `TODO.md` item end to end in a worktree).
- **Codex CLI**: spawn agents explicitly; custom agents are TOML in `.codex/agents/` (`name`, `description`, `developer_instructions`). Prefer parallelism for read-heavy work and be careful with concurrent writes.
- **opencode**: `Task` tool and `@name` mentions; custom agents in `.opencode/agents/*.md` with `mode: subagent`.
- **pi / oh-my-pi (`omp`)**: `task` and `wait` tools; custom agents in `.omp/agents/*.md` or `pi` agent extensions.

When the environment has no subagents, do not invent them: split the work into independent steps and read only what you need.
