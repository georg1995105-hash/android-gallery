# Agent instructions — Android Gallery

Read `README.md`, relevant sections of `PROJECT_STATUS.md`, and only the specification/files needed for this task. Work only in this repository. Do not modify the separate file manager or unrelated projects.

- Complete the requested change end-to-end: diagnose, make the smallest safe fix, test the changed behavior, and provide an installable APK only when requested or needed for the task. Do not stop after a plan or an intermediate status report.
- Preserve existing features, MediaStore data safety, original photo bytes, LaMa model/SHA-256, signing configuration and package identity. Never alter secrets, signing keys, or destructive behavior without explicit authorization.
- Prefer one local compile or targeted unit test followed by one relevant user-facing scenario. For touch/UI changes, verify the affected gesture and system Back behavior on one emulator profile; use phone and tablet only when layout differences matter. Do not run multiple overlapping CI jobs or broad suites by default.
- Fix compilation errors in tests locally before invoking long emulator workflows. If a CI job fails, inspect its actual failure; change the relevant cause and rerun the failed scope, rather than launching more full runs blindly.
- Cloud environments may lack Android SDK or /dev/kvm. Use the existing GitHub Actions workflows only when necessary and do not introduce extra CI infrastructure, proxy workarounds, branches or tags without a concrete need. Do not claim device testing from build success.
- Keep the existing test-signing/personal-signing separation; do not generate or substitute an owner release key. No publishing or public release without an explicit request.
- Preserve concurrent agent work: use your task branch; do not reset, force-push, or overwrite others' edits. Merge or push only your checked changes using ordinary Git workflow.
- Report briefly: changed files/commit, verified results with CI links when available, APK link if produced, and anything NOT_TESTED or blocked. Avoid waiting or asking the owner to transfer commands for routine steps.
