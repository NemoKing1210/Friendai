@AGENTS.md

# Claude Code specifics

The shared project guide is `AGENTS.md` (imported above) for commands, rules, testing and git hygiene, with `ARCHITECTURE.md` as the package/flow/persistence/protocol reference and `GLOSSARY.md` for terms. Read the `ARCHITECTURE.md` section a task needs instead of importing the whole file (grep its `^#{2,3} ` headings first); `architecture/PACKAGE_MAP.md` lists every package with its entry classes and the [`navigating-code`](.agents/skills/navigating-code/SKILL.md) skill has lookup recipes. This file adds only what is specific to working with Claude Code here.

## Working style

- **Chat with the maintainer in Russian; write everything in the repository in English** (code, comments, docs, commit messages, config defaults). The two never mix: do not put Russian in files except the `ru_ru.json` translations.
- Never add `Co-Authored-By: Claude` or any other attribution to commits or PR descriptions, even if a tool or template suggests it.
- Do not commit `docs/` (git-ignored specs and plans). If asked to write a design or plan, write it under `docs/superpowers/` and leave it uncommitted.
- Destructive git operations (history rewrites, force pushes, deleting branches/worktrees) need explicit approval each time, and may be blocked by the permission classifier. If one is blocked, do not work around it — print the exact command for the maintainer to run.

## Test jar for the maintainer

- After any change to code or resources (fix, improvement, new feature), refresh `test-builds/friendai-<version>.jar` with `./gradlew assemble` (or just `./gradlew exportTestJar`, which skips the sources jar) — it packages without running the test suites, and `exportTestJar` runs automatically after `assemble`. Bump `mod_version` first when the change calls for it (see "Versioning" in `AGENTS.md`), so the jar name carries the new version. Tell the maintainer the jar path and the new version. The folder is git-ignored; never commit it.
- **`exportTestJar` does not touch the game's `mods/` folder.** When the maintainer is going to launch the game with this build, finish with `./gradlew deployTestJar` (or run `assemble`, whose finalizers are both tasks) and report the `Deployed <jar> to <path>` line; otherwise the launcher keeps loading the previous jar. It targets `TEST_BUILD_PATH` from the root `.env` and skips silently when that is unset.

## Environment (Windows)

- Shell: Git Bash and PowerShell are both available. In Bash, spell commands out plainly; compound commands with computed command names or `cd` into other directories can be refused inside a git worktree.
- Gradle must run on JDK 25. If `java -version` shows an older JDK, prefix commands with `JAVA_HOME="<jdk-25 path>"` (a Temurin 25 install is usually under `C:\Program Files\Eclipse Adoptium\`). `org.gradle.java.home` in `~/.gradle/gradle.properties` was tried and was not picked up.
- A full `./gradlew build` prints a lot (the GameTest server log). Redirect it to a file and grep for `error:`, `FAILURE`, `GAME TESTS COMPLETE`, `All .* passed`, or `failed`:

  ```bash
  JAVA_HOME="..." ./gradlew build --console=plain -q > /tmp/build.log 2>&1; grep -n "error:\|FAIL\|failed\|GAME TESTS\|passed" /tmp/build.log
  ```

- `runClient` opens a real window. To smoke-test startup, start it in the background, wait for the title screen, read the log for `Friendai initialized` and exceptions, then kill the `KnotClient` java process. It cannot test the settings screen, voice or real providers.

## Verification habits for this repo

- Tests are not a prerequisite for a commit; commit a coherent change when it is ready. Run only your own group's tests (see "Test scope" in `AGENTS.md`); the full `./gradlew build` is left to CI at merge to `main`. When you claim tests pass, you must have run them and read the result, not assumed it — report the group you ran, its unit-test count and, if you ran one, the GameTest line, and say the full suite was left to CI.
- Changing anything in `llm/protocol`, `brain`, or tool handling: re-read rules 3–6 in `AGENTS.md` and make sure the matching regression tests still exist.
- When a Minecraft or Fabric API name does not compile, look it up in the decompiled sources / with `javap` (see `AGENTS.md`), do not guess variants.
- If a GameTest fails only in the full run, suspect cross-test interference in the shared world before suspecting the code under test.

## Where things are

- Package lookup: `architecture/PACKAGE_MAP.md` (path → owns → entry classes); lookup recipes: `.agents/skills/navigating-code/SKILL.md`.
- Entry points: `FriendaiMod` (common), `FriendaiClient` (client), `ModMenuIntegration` (optional).
- Tools and skills: `server/agent/tools/FriendaiTools.java`, `task/builtin/`.
- The prompt: `agent/turn/PromptBuilder.java`. The agent loop: `agent/turn/CompanionBrain.java`.
- Speech input: engine `features/speech/stt/` (pure protocols and presets), `voice/stt/`, `client/voice/VoiceRuntime.java` (provider selection), `client/voice/CloudStt.java`, `client/voice/WhisperLocalStt.java`.
- Speech output: engine `features/speech/tts/` (pure protocols and presets), `voice/tts/`, `client/tts/SpeechRuntime.java` (queues, synthesizes and plays), sent from `chat/CompanionSpeaker.java`.
- Voice settings: `infrastructure/config/ClientConfig.java` (version 11) and `infrastructure/config/VoiceDraft.java` (pending edits per provider).
- Provider presets and routing: `agent/llm/provider/ProviderRegistry.java`.
- Translations: `src/main/resources/assets/friendai/lang/`.
