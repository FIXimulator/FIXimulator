# Agent development instructions

Use `.github\copilot-instructions.md` for build/test commands, architecture, and code conventions. Use `README.md` for interactive FIX scenarios and configuration reference. These instructions apply to the entire repository.

## Scope changes to the correct runtime

- Determine whether the task affects the Ant/NetBeans acceptor, Maven console initiator, or their FIX contract before changing dependencies or language features. They do not share a build or QuickFIX/J version.
- Trace protocol behavior through the typed handler in `FIXimulatorApplication`, the affected `Order`/`Execution` state, outgoing report construction, and the corresponding Swing action. For client changes, trace console dispatch through the sent message and received execution-report handling.
- Treat the README roadmap as proposed work, not existing functionality. Do not assume a headless entry point, deterministic matching engine, or automated scenario harness.
- For GUI changes, account for the paired NetBeans `.form` and generated Java regions. For configuration changes, account for the active configuration's UI save behavior.

## Validate without disturbing session state

- Build the changed component with its own toolchain. Report missing tools or incompatible compiler levels explicitly; a successful Maven client build does not validate the acceptor.
- No automated test sources currently exist. Use the documented test targets when adding tests, and distinguish a successful empty test phase from exercised behavior.
- For FIX behavior, validate the affected messages against the running acceptor and check reports and order state. Ensure manual acknowledgement or the relevant automation flags match the scenario.
- Before launching either application, check for an existing simulator on the configured port. Use an isolated configuration/port for additional instances rather than stopping an unrelated process.
- Manual runs can modify active configuration, tracked logs, and persistent sequence stores. Review these changes separately from source changes.
- Do not run `reset.bat` or clear either side's session store as routine cleanup. Only reset intentionally for the requested sequence scenario, with the affected application stopped.
- Review tracked `build`/`dist` changes after Ant builds. Keep generated binaries, runtime logs, and local NetBeans settings out of source-only changes unless their update is explicitly requested.

Keep shared repository facts consistent between this file and `.github\copilot-instructions.md` when build, runtime, or validation behavior changes.
