# FIXimulator repository instructions

Read the root `AGENTS.md` for the agent development workflow. `README.md` documents operation, configuration, and manual FIX scenarios.

## Build and validation

The acceptor and console client are independent Maven projects requiring JDK 17 or newer.

| Component | Working directory | Command |
| --- | --- | --- |
| Swing acceptor: package | Repository root | `mvn -B package` |
| Swing acceptor: tests | Repository root | `mvn -B test` |
| Console client: package | `fixclient` | `mvn -B package` |
| Console client: test phase | `fixclient` | `mvn -B test` |

- Both projects use the locally installed iTasks QuickFIX/J fork version 3.0.3-oms.1 at commit 8e8c268f62eb14defeb0324e37e617f9ee960a8b; follow the README fork-install instructions before building. The old Ant/NetBeans configuration and bundled libraries remain legacy artifacts.
- The console client requires JDK 17 or newer. Its packaged executable is `fixclient\target\fixclient-1.0.0-shaded.jar`.
- Acceptor tests live under `test`; run one with `mvn -B "-Dtest=EngineUpgradeTest" test` from the repository root.
- Client tests live under `fixclient\src\test\java`; run one from `fixclient` with `mvn -B "-Dtest=FixClientTest" test`.
- No lint or formatter command is configured.
- The acceptor Maven build writes `target\fiximulator-0.41.jar`. Existing tracked `build` and `dist` artifacts are not regenerated.

For manual protocol validation, start `java -jar target\fiximulator-0.41.jar` from the repository root with a graphical display. In a separate terminal, change to `fixclient` and run `java -jar target\fixclient-1.0.0-shaded.jar client.cfg`. Use `demo` for order submission, replacement, and cancellation; use `test`, `seq`, `logout`, `reset`, and `logon` for session scenarios. Inspect execution reports and UI state, not just successful connection.

Before launching, check whether the configured port is already in use; isolate additional instances with a separate working directory/configuration and port. Manual runs can modify active configuration, logs, and sequence stores. Do not run `reset.bat` or clear either session store as routine cleanup; reset only for an intentional sequence scenario with the affected application stopped. See `AGENTS.md` for the validation workflow.

## Architecture

- The desktop entry point is `ui.FIXimulatorFrame.main`. `core.FIXimulatorQaRunner` is the headless entry point and accepts an optional configuration path.
- `core.FIXimulator` loads the chosen session configuration and instruments, constructs `FIXimulatorApplication`, and exposes shared application, instrument, and message collections through static accessors. Session persistence always uses `FileStoreFactory`; optional JDBC logging does not replace the file session store.
- `FIXimulatorApplication` implements QuickFIX/J `Application` and extends `MessageCracker`. `fromApp` records incoming application messages and dispatches typed FIX 4.2 and FIXT 1.1/FIX 5 order handlers. New, cancel, and replace requests become `Order` objects. UI actions and automatic responses call the same acknowledgement, cancellation, replacement, and execution methods.
- `Order`, `Execution`, and `IOI` hold simulator state; their collection classes back Swing table models. Table model constructors register callbacks with the collections, and collection mutations call the models' `update()` methods. This is direct UI coupling, not an observer bus or a headless service.
- Outgoing reports are assembled in `sendExecution` and IOIs in `sendIOI`. Both route through `sendMessage`, which adds configured on-behalf-of headers and sends to the current session. `toApp` records outgoing application messages.
- `FIXimulatorMatchingEngine=Y` routes supported order actions through a deterministic price-time matching engine; the default FIX 4.2 profile leaves this disabled. Matching events drive initial Nasdaq ITCH 5.0/SoupBinTCP 4.0 output and CSE FAST UDP multicast output when their respective flags are enabled. FAST TCP snapshot/replay is not implemented.
- `LogMessage` and `util` helpers interpret raw FIX fields and repeating groups using the session data dictionary for the message-detail UI. File/JDBC protocol logging is configured separately from this in-memory display.
- `fixclient` is a standalone console `SocketInitiator`, built independently from the acceptor. `org.itasks.fixclient.FixClient` owns console dispatch, order tracking, execution-report processing, and session controls.

## Repository-specific conventions

- Keep acceptor changes in the existing `edu.harvard.fas.zfeledy.fiximulator` packages and compatible with Java 17.
- Configure the acceptor Maven build in root `pom.xml`; `nbproject\build-impl.xml` is generated and the old Ant configuration has not been migrated.
- `FIXimulatorFrame.java` is paired with `FIXimulatorFrame.form`. Preserve NetBeans `GEN-BEGIN`/`GEN-END` regions and keep form/layout changes synchronized through the form editor; put behavior in the existing event handlers or core methods.
- Preserve collection/table-model callback registration when changing initialization or adding validation harnesses. Several collection mutations assume a model has already registered, and table models obtain shared state through static accessors.
- FIX status, side, type, and time-in-force values are stored as protocol characters; model getters also provide display strings. Use `getFIX...` accessors and QuickFIX field constants for outgoing messages rather than UI labels.
- Cancel and replace requests create new `Order` records and look up previous state through `OrigClOrdID`. `OrderSet.getOrder(String)` accepts simulator `OrderID` or client `ClOrdID`; preserve both identities and the original-client-ID chain.
- Order actions must update both model state and outgoing report fields, including status, leaves quantity, cumulative quantity, and average price, then notify the relevant collection/table model.
- `FIXimulatorCachedObjects` bounds the recent order, execution, IOI, and message collections (default 50). These are caches, not durable complete order histories; lookup-dependent changes must account for eviction.
- Paths are working-directory-relative. The desktop entry point loads `config\FIXimulator.cfg`; the headless runner accepts a config preset such as `config\FIXimulator_CSE_FIX50SP2.cfg`. UI save operations still write back to the default active files.
- Simulator-specific flags use the `FIXimulator...` prefix and QuickFIX/J `SessionSettings` boolean values `Y`/`N`. Keep settings consumers, UI controls, and documented defaults consistent.
- Default connectivity is FIX 4.2 on localhost port 9878: acceptor `FIXIMULATOR` to `BANZAI`, client `BANZAI` to `FIXIMULATOR`. Automatic acknowledgement/cancel/replace and ITCH/FAST output flags default to `N`; accept requests in the UI or explicitly enable automation when validating.
- The DSE demo binds loopback. Its separate mTLS template requires an externally supplied key store, client trust store, passwords and deployment-approved TLS/network policy; never commit credentials.
- Order/execution prices and quantities are `BigDecimal`. Average prices use exact accumulated execution value and DECIMAL128 rounding as a QA default, not an exchange-certified rule.
- The acceptor's sequence state lives in root `data`; the client's lives in `fixclient\target\store`. The client currently defaults to `ResetOnLogon=Y`. Sequence-rejection scenarios require deliberately setting `ResetOnLogon=N`; console `reset` is allowed only while logged off and marks the next logon with `ResetSeqNumFlag=Y`.
