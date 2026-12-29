# Agent development instructions

Use `.github\copilot-instructions.md` for build/test commands, architecture, and code conventions. Use `README.md` for interactive FIX scenarios and configuration reference. These instructions apply to the entire repository.

## Scope changes to the correct runtime

- Determine whether the task affects the Maven acceptor, independent Maven console initiator, or their FIX contract before changing dependencies or language features. Both use the pinned locally installed iTasks QuickFIX/J fork; see the README for installation.
- Trace protocol behavior through the typed handler in `FIXimulatorApplication`, the affected `Order`/`Execution` state, outgoing report construction, and the corresponding Swing action. For client changes, trace console dispatch through the sent message and received execution-report handling.
- Treat the README's remaining-work section as proposed work, not existing functionality. The acceptor has an optional deterministic matching engine, a headless `FIXimulatorQaRunner`, and initial ITCH/FAST output modules; do not assume exchange certification or a complete scenario harness.
- For GUI changes, account for the paired NetBeans `.form` and generated Java regions. For configuration changes, account for the active configuration's UI save behavior.

## Validate without disturbing session state

- Build the changed component with its own Maven project and JDK 17 or newer. A successful Maven client build does not validate the acceptor.
- Run the acceptor tests from the repository root with `mvn -B test` and client tests from `fixclient` with `mvn -B test`.
- Feed tests cover SoupBinTCP framing/replay, ITCH encoding, and CSE FAST template encoding; they do not establish interoperability with exchange certification systems.
- For FIX behavior, validate the affected messages against the running acceptor and check reports and order state. Ensure manual acknowledgement or the relevant automation flags match the scenario.
- Before launching either application, check for an existing simulator on the configured port. Use an isolated configuration/port for additional instances rather than stopping an unrelated process.
- Manual runs can modify active configuration, tracked logs, and persistent sequence stores. Review these changes separately from source changes.
- Do not run `reset.bat` or clear either side's session store as routine cleanup. Only reset intentionally for the requested sequence scenario, with the affected application stopped.
- The DSE demo binds loopback; the separate mTLS template needs private certificates, trust stores and an approved deployment policy. Never commit credentials.
- Keep generated binaries, runtime logs, and local NetBeans settings out of source-only changes unless their update is explicitly requested. The Maven acceptor build writes to `target`; the legacy Ant/NetBeans build has not been migrated.

Keep shared repository facts consistent between this file and `.github\copilot-instructions.md` when build, runtime, or validation behavior changes.
