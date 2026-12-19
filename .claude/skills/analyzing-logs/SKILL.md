---
name: analyzing-logs
description: Use when the maintainer asks to analyze Friendai game or companion logs for errors, wrong logic, stalls, slowdowns or improvement and optimization opportunities ("анализ логов", "разбери логи", "что не так в логах", "что можно улучшить по логам", "как сделать компаньона лучше"). Reports the findings and files each one that needs work as a new TODO.md item.
---

# Analyzing game logs

## Overview

Read the session's evidence, follow each suspicious record back to the turn or task that caused it, and decide — against the code — whether the log shows a defect, a misleading report, expected behavior or an improvement opportunity. An improvement is behavior that is not wrong but that the log shows can be made more effective, cheaper, faster or more natural for the companion. The output is a report and one new `TODO.md` item per finding that needs work; nothing else is edited.

The log surface is described in `README.md`, "Logs" (paths, settings, commands) and `ARCHITECTURE.md`, `foundation/diagnostics` plus the task-diagnostics paragraph (what each record kind carries). Read both before the first query.

## Write contract and privacy

- **The only repository files this skill writes are `TODO.md`** (appended new items only, see "Filing TODO items") **and the local audit report** under `docs/superpowers/audits/` (git-ignored, never committed). No code, guide, configuration or log edits; never change the logging level. Never commit anything except `TODO.md`.
- Raising the level on a server that carries other players' chat needs their knowledge; never do it on your own.
- Quote the minimum: a `seq`, an `event`, a short `msg` or one `data` field. Never a whole prompt or reply body, a full stack, coordinates the finding does not need, or any secret.
- A bundle or a `detailed` file is not pasted anywhere outside the local report unread.

## Locating the files

Try in order and stop at the first that exists; record every root searched:

1. The path the maintainer pasted, or the one `/friendai logs path` printed.
2. The newest `<world>/friendai/logs/` tree under `run/saves/` in this checkout.
3. The client tree `run/logs/friendai/client/`, with its `index.jsonl` naming the world each session belonged to.
4. The standard launcher game directories: `%APPDATA%\.minecraft`, `%APPDATA%\ModrinthApp\profiles\<profile>`, `%APPDATA%\PrismLauncher\instances\<instance>`. Each save keeps `friendai/logs/`; the shared `logs/friendai/` holds the client records.
5. `logs/latest.log` and `crash-reports/` beside the game directory the tree came from.
6. `build/gametest-shards/<class>.log` and the build log when the question is about tests.

A guessed path is never reported as found. When no durable tree exists anywhere — a dev `run/` checkout routinely has `latest.log` and no JSONL — read what does exist, say plainly that the mod's own records are absent, and ask for the path or the world. That is a normal outcome, not a failure.

## Inventory

- List files newest-first with size and modification time; read a session's `.md` digest first, then the matching `.jsonl`.
- File names: `boot-<id>.jsonl` (server), `session-<time>-<id>.jsonl` (owner), `client-<id>.jsonl`; a rotation adds `-2`, `-3` before the extension. Each has an `.md` digest; each tree has a `README.md`. An older digest belongs to an older boot.
- Read the header record first: `head -1 "$f" | jq '{level, categories, world, mod, minecraft, started}'`. Its `level` is the configured detail level. At `normal`, prompt, reply and tool bodies are absent by design — a missing body is not evidence of a bug.

## Record shape

Records are JSONL. Field names from `LogJson`:

`seq`, `timeMillis`, `level` (lowercase), `category` (lowercase), `kind` (`header`, or `USER`, `ASSISTANT`, `TOOL_CALL`, `TOOL_RESULT`, `ERROR`, `TASK`, `MANUAL`, `PLANNER`, `REQUEST`, `RESPONSE`), `event`, `owner`, `companion`, `session`, `turn`, `plan`, `job`, `task`, `toolCall`, `cause`, `durationMs`, `data` (string values), `msg`, `error` (`type`, `msg`, `stack`).

The header line has `kind: "header"`; exclude it from every record query.

## Triage queries

Run over the selected window (one session, one boot, or the last N minutes by `timeMillis`). `jq` on Git Bash:

```bash
f=session-*.jsonl
# error and warn records
jq -c 'select(.kind != "header" and (.level == "warn" or .level == "error")) | {seq,timeMillis,level,category,event,msg,cause}' "$f"
# gaps, stalls and long episodes
jq -c 'select(.kind != "header" and (.event == "clock.gap" or (.event | test("^task\\.(progress|phase|hold)$")) or (.durationMs // 0) > 5000)) | {seq,event,cause,durationMs,data,msg}' "$f"
# refusals and blockers
jq -c 'select(.kind != "header" and (.event | test("^(task\\.reject|queue\\.block|plan\\.failed|plan\\.fallback)$"))) | {seq,event,plan,job,task,msg,cause}' "$f"
# claimed completion against verified outcome
jq -c 'select(.kind != "header" and (.event | test("^(outcome\\.check|plan\\.finish|task\\.finish|inventory\\.delta)$"))) | {seq,event,plan,job,task,data,msg,cause}' "$f"
# provider trouble, retries, dropped records
jq -c 'select(.kind != "header" and (.event | test("^(llm\\.(retry|error|discarded)|event\\.dropped|log\\.(dropped|suppressed|health))$"))) | {seq,event,msg,data,cause}' "$f"
# routing and planning decisions
jq -c 'select(.kind != "header" and (.event | test("^(route\\.decision|plan\\.(request|delivered|start))$"))) | {seq,event,plan,turn,data,msg}' "$f"
```

PowerShell equivalent for one query (the rest follow the same shape):

```powershell
Get-Content $f | ForEach-Object { $_ | ConvertFrom-Json } |
    Where-Object { $_.kind -ne 'header' -and $_.level -in 'warn','error' } |
    Select-Object seq, timeMillis, level, category, event, msg, cause
```

Then look for patterns, not only single lines: the same `event` repeated for one `plan`/`job`/`task`, the same blocker text twice (`AcquisitionAttempts.MAX_SAME_BLOCKER`), a `task.finish` claiming success with no matching `inventory.delta`, a quiet period with no `task.progress`, `log.dropped`/`log.suppressed` that explains a suspected gap.

### Improvement and optimization queries

```bash
# companion effectiveness windows and task outcomes
jq -c 'select(.kind != "header" and (.event | test("^(effectiveness\\.window|outcome\\.check|inventory\\.delta|task\\.(start|finish|cancel|reject))$"))) | {seq,timeMillis,event,plan,job,task,toolCall,msg,cause,data}' "$f"
# task durations, phases, holds and waits
jq -c 'select(.kind != "header" and ((.event | test("^task\\.(phase|hold|resume|progress)$")) or ((.durationMs // 0) > 1000))) | {seq,event,cause,durationMs,data,msg}' "$f"
# planner, routing, instruction skills and repeated blockers
jq -c 'select(.kind != "header" and (.event | test("^(route\\.decision|plan\\.(request|delivered|failed|fallback)|planner\\.attempt|skill\\.select|diagnostic\\.loop)$"))) | {seq,event,plan,turn,msg,cause,data}' "$f"
# provider cost, context shape, retries and latency
jq -c 'select(.kind != "header" and (.event | test("^llm\\.(request|response|usage|attempt|retry)$"))) | {seq,event,durationMs,msg,data,cause}' "$f"
# tool calls and results, including errors
jq -c 'select(.kind != "header" and (.event | test("^tool\\.(call|result)$"))) | {seq,event,toolCall,msg,cause,data}' "$f"
# server tick cost and shared budgets
jq -c 'select(.kind != "header" and (.event | test("^(server\\.tick_cost|budget\\.snapshot)$"))) | {seq,event,msg,data}' "$f"
# autonomy shifts, waits and team outcomes
jq -c 'select(.kind != "header" and (.event | test("^(shift\\.(start|end|wait|report)|team\\.(outcome|report|handoff|dependency))$"))) | {seq,event,durationMs,msg,cause,data}' "$f"
# client speech timing, drops and errors (client tree)
jq -c 'select(.kind != "header" and (.event | test("^speech\\.(summary|play|drop|error|stream)$"))) | {seq,timeMillis,event,durationMs,msg,data}' "$f"
```

**Plain-text logs.** `latest.log` and a crash report carry no JSONL fields, so the queries above do not apply and there is no `cause` chain: the timestamp is the timeline. Filter with `grep -nE '\b(ERROR|FATAL)\b'`, `grep -nE '\bWARN\b'`, `grep -ni 'friendai'` and `grep -nE 'Exception|Caused by'`; correlate the times with the crash report's `Time:` line and read the top stack frame before calling anything a defect. A development-environment warning ("missing files", "refmap", "post effect does not exist") is normally noise, not a finding.

## Cause tracing

- Every record carries `cause` = the `seq` that started it (0 when none). Walk it upward until 0 and write a `seq`-ordered timeline.
- `seq` is the file sequence; the live ring's pagination ID is a different identifier. Never mix them.
- Bounded walk, and stop at a cause that is not in the selected file (a rotation boundary) — say so.

## Code mapping

For each suspicious record, find the emitter and read it:

- `engine/src/main/java/dev/friendai/foundation/diagnostics/LogEvents.java` for the event constants;
- the task or service named in `task`/`toolCall`/`event` (grep the event string);
- the message key or typed reason in `msg`/`data`.

Decide and state which of the four it is: a **defect** (the code does something wrong), a **misleading report** (the behavior is right, the record says otherwise), **expected** (the record documents a normal path), or an **improvement** (the behavior is right, but the log shows a measurable gap in companion quality, cost, speed or feel — see "Improvement and optimization pass"). Quote `path:line`.

## Improvement and optimization pass

Beyond classifying records, read the log for what the companion could do better: behavior that works but is measurably ineffective, slow, costly or unnatural. This pass looks for patterns supported by records and the code, not a feature wishlist.

| Signal | What to read | Example finding |
|---|---|---|
| Behavior quality | `effectiveness.window` counters (`goals.verified` vs `goals.unverified`, `completions.refused`, `duplicates.refused`, `interrupts`/`interrupt.maxTicks`, `remedies.repeated`, `clarifications`, `taskWallMs` vs `activeTicks`, `waitMs`/`waitIntervals`, `unexplainedIdleMs`); `shift.end` with `success=false` and the same `diagnosisKind`/`diagnosisDetail`; `planner.attempt`/`plan.failed`/`plan.fallback` with the same failure; `event.dropped` and `assistant.suppressed` reasons | "Most shifts end on the same blocker and the next plan repeats it" |
| Reliability and recovery | repeated `diagnostic.loop` blockers, repeated `task.reject`/`task.cancel`/`task.restore`, `llm.retry` counts and `status`, repeated `plan.fallback` | "The same recovery remedy runs twice per shift" |
| Provider cost and latency | `llm.request` (`systemChars`, `historyChars`, `schemaChars`, `messages`, `tools`), `llm.response` `durationMs` and token fields (`inputTokens`, `outputTokens`, `cacheReadTokens`, `cacheWriteTokens`), `skill.select` instruction chars and mandatory overrun | "Instruction selection overruns the prompt budget on most turns" |
| Tick and search cost | `server.tick_cost` (`worstTickMs`, `worstStage`, `worstStageMs`, per-stage `p95Ms`), `budget.snapshot` exhausted grants, long `taskWallMs` against `activeTicks` | "One stage owns most of the worst tick" |
| Tool and prompt clarity | `tool.result` at `ERROR` for the same tool or the same malformed arguments, repeated refusals with the same message key | "The model passes the same wrong argument shape to one tool" |
| Speech and client feel | `speech.drop`/`speech.error` reasons, `speech.summary` and `speech.play` timing, `speech.stream` gaps | "Replies are dropped before play when two arrive together" |

Rules for an improvement finding:

- **Evidence first.** A single slow task or one retry can be world or network noise. A finding needs a repeated pattern, a measured window ratio, or a count across the selected window; state the numbers and quote `seq`/`cause`.
- **Ground it in the code you read.** Read the emitter, policy, prompt or tool description that owns the behavior and quote `path:line`. Check the current behavior against `AGENTS.md`, "Verify existing behavior before proposing a change": do not propose a feature the code already implements or one already covered by an open `TODO.md` item.
- **Propose the smallest change.** Name the policy, prompt, tool description, threshold or hot path to change and the expected observable result (better ratio, fewer calls, fewer ms, shorter prompt, fewer drops). A redesign, new dependency, package restructure or model or platform swap is the maintainer's decision: include one only when the log evidence requires it, and say the item needs a spec.
- **State the measurement.** An improvement item's **Done when** names the metric, the unit and the conditions to compare before and after (same window, world, provider and model); a quality item names the covering GameTest or manual scenario. Do not invent a target number the logs cannot support.
- **At `normal` level, DEBUG records are absent by design.** `llm.request`, `llm.response`, `llm.usage`, `skill.select`, `server.tick_cost`, `budget.snapshot` and non-partial `effectiveness.window` records are written at `detailed`/`trace`. A missing record makes that finding unverifiable, not absent; never raise the level on your own.

## Cross-checks

- `latest.log` and `crash-reports/`: a stack trace or a crash around the same time.
- A failed GameTest class from `build/gametest-shards/<class>.log` or the CI shard log.
- The client tree when the symptom is on the client (`client-*.jsonl`, `index.jsonl`).
- When the log names an item or a spec (`plan.md` named in `TODO.md`), read it for the intended behavior.

## Symptom mode

When the maintainer names one symptom, run the triage that applies to it, trace every matching record, and list the queries you skipped instead of pretending the full sweep ran.

## Filing TODO items

Every finding that needs code or product work gets one new item — a defect, a misleading-report fix, or a supported improvement or optimization. A finding that is expected, unverifiable, or already covered by an open item gets none and the report says why. The rules in `AGENTS.md`, "Working from TODO.md", apply; this is the only file the skill writes.

- **Check the file before the first edit.** `git status --porcelain TODO.md` must print nothing, because a dirty file may hold another session's edit or claim — stop and report it. `grep -n 'Retired numbers' TODO.md` gives **N**, the highest number ever issued; the next free number is **N+1**. Never derive it from the visible items, because a cleared range stays retired.
- **Append at the bottom of `## Items`**, newest last, one blank line between blocks. Each item is `- [ ] **<number>. <title>.**` followed by the evidence (`path:line`, and the log file plus `seq`/`cause`) and a **Done when** clause. For an improvement or optimization item, the evidence includes the measured baseline and **Done when** names the metric, unit and comparison conditions (or the covering GameTest or manual scenario). Write in English, matching the surrounding items.
- **File one item per finding**, sized so a session can take it whole; fold closely related findings into one item with sub-points instead of issuing numbers for slices. The report keeps the detail; the item carries what the next session needs.
- **Never touch an existing item**: no edit, tick, claim (`[~]`), rename, renumber or delete, no sub-item moved, and no change to the `**Retired numbers.**` line — a range is retired when the list is cleared, not when items are added.
- **Commit only `TODO.md`** as `docs(todo): file log audit findings as items <first>-<last>`; the report stays uncommitted (`docs/` is git-ignored). If `TODO.md` was clean at the start but changed under you during the run, keep your lines, let git resolve the overlap, and never overwrite the other session's work.

## Report

Write `docs/superpowers/audits/YYYY-MM-DD-logs-<scope>.md`, in English:

```
mode: full | symptom: <text>
head: <sha>
dirty: none | <paths>
level: <off|normal|detailed|trace>
window: <date/time range, boot id or session file>
files: <paths read>
```

Then the findings in the shared schema (`area`, `severity`, `category`, `location`, `evidence`, `impact`, `proposal`, `verification`), with log evidence as file plus `seq`/`cause`; an improvement finding uses `category: improvement` (or `perf` for tick or wall time), states the measured gap in `impact`, and names the smallest change and its measurement in `proposal` and `verification`. Then `## Not read` (files skipped, queries skipped, rotations not opened); then `## TODO items filed` — the numbers and the commit, or why a finding got none.

Finish with a short Russian chat summary: the window and files, counts of defects, misleading reports and improvements, the top findings, the filed item numbers and the commit, the report path. `docs/` is git-ignored; never commit the report. Everything written to the repository stays English (except the `*.json` translations); only the chat summary to the maintainer is Russian.

## Red flags — STOP

| Thought | Reality |
|---|---|
| "The JSONL is missing, so there is no evidence" | `latest.log` and crash reports are evidence too. Say what was read and what was not. |
| "`normal` level hid the prompt — that is the bug" | At `normal`, bodies and DEBUG records are absent by design. Say it is unverifiable, not missing. |
| "One slow task or one retry needs optimization" | A finding needs a repeated pattern or measured window numbers, grounded in the owning code. |
| "The companion would be better with feature X" | Only evidence-backed gaps from the selected window get an item; a wishlist is not a finding. |
| "I'll propose a rewrite or a different model" | Name the smallest change with its measurement; a redesign or model swap is the maintainer's decision and needs a spec. |
| "An improvement item needs no baseline" | Its evidence carries the measured baseline and **Done when** the metric, unit and comparison conditions. |
| "I found a folder, so it is the right world" | `index.jsonl`, the header's `world`, and `/friendai logs path` decide. Several worlds mean ask. |
| "The report can quote the whole reply" | Minimum fields only; no full bodies, stacks, coordinates or secrets. |
| "I'll turn on `trace` to see more" | Never on your own, especially on a server with other players' chat. |
| "The record says it failed, so the code is broken" | It may be a correct refusal or a misleading label. Read the emitter. |
| "One suspicious line is one finding" | A pattern in a `plan`/`task` history is the finding; a single line may be a normal path. |
| "I'll fix the code or wording while I'm here" | Report and file an item; only `TODO.md` gains lines. |
| "The file's highest number is the next free one" | Take N from the `**Retired numbers.**` line and file N+1; a cleared range stays retired. |
| "I'll tick the item because I also fixed it" | This skill only files; the work and its tick belong to `executing-todo-items`. |
