# FIXimulator repository instructions

Read the root `AGENTS.md` for the agent development workflow. `README.md` documents operation, configuration, and manual FIX scenarios.

## Build and validation

The acceptor and console client are independent projects with different Java requirements.

| Component | Working directory | Command |
| --- | --- | --- |
| Swing acceptor: clean and package | Repository root | `ant clean jar` |
| Swing acceptor: JUnit target | Repository root | `ant test` |
| Console client: package | `fixclient` | `mvn -B package` |
| Console client: test phase | `fixclient` | `mvn -B test` |

- The acceptor uses bundled libraries in `lib` and Ant/NetBeans configuration in `nbproject\project.properties`. Its source and target levels are Java 1.5; use a compatible compiler such as JDK 8. JDK 17/21 cannot compile the configured source level unchanged.
- The console client requires JDK 17 or newer and resolves its own QuickFIX/J dependencies through Maven. Its packaged executable is `fixclient\target\fixclient-1.0.0-shaded.jar`.
- There are currently no test source files in either project. The acceptor has generated JUnit targets and bundled JUnit libraries; its configured test source root is `test`. Once a test exists, run a single test from the repository root with `ant test-single "-Djavac.includes=**\OrderTest.java" "-Dtest.includes=**\OrderTest.java"`, replacing `OrderTest.java` with the actual test filename. Both selectors are required.
- The client has no test-framework dependency configured. After adding one and a test under `fixclient\src\test\java`, run a single client test from `fixclient` with `mvn -B "-Dtest=FixClientTest" test`, replacing `FixClientTest` with the actual test class name.
- No lint or formatter command is configured.
- `ant clean jar` removes and recreates `build` and `dist`, which contain tracked binaries. Review the resulting diff rather than including rebuilt artifacts incidentally.

For manual protocol validation, start `java -jar dist\FIXimulator_0.41.jar` from the repository root with a graphical display. In a separate terminal, change to `fixclient` and run `java -jar target\fixclient-1.0.0-shaded.jar client.cfg`. Use `demo` for order submission, replacement, and cancellation; use `test`, `seq`, `logout`, `reset`, and `logon` for session scenarios. Inspect execution reports and UI state, not just successful connection.

Before launching, check whether the configured port is already in use; isolate additional instances with a separate working directory/configuration and port. Manual runs can modify active configuration, logs, and sequence stores. Do not run `reset.bat` or clear either session store as routine cleanup; reset only for an intentional sequence scenario with the affected application stopped. See `AGENTS.md` for the validation workflow.

## Architecture

- The entry point is `ui.FIXimulatorFrame.main`, not `core.FIXimulator`. It creates `FIXimulator`, starts the QuickFIX/J `SocketAcceptor`, and opens the Swing frame on the event dispatch thread.
- `core.FIXimulator` loads the active session configuration and instruments, constructs `FIXimulatorApplication`, and exposes shared application, instrument, and message collections through static accessors. Session persistence always uses `FileStoreFactory`; optional JDBC logging does not replace the file session store.
- `FIXimulatorApplication` implements QuickFIX/J `Application` and extends `MessageCracker`. `fromApp` records incoming application messages and dispatches typed FIX 4.2 handlers. New, cancel, and replace requests become `Order` objects. UI actions and automatic responses call the same acknowledgement, cancellation, replacement, and execution methods.
- `Order`, `Execution`, and `IOI` hold simulator state; their collection classes back Swing table models. Table model constructors register callbacks with the collections, and collection mutations call the models' `update()` methods. This is direct UI coupling, not an observer bus or a headless service.
- Outgoing reports are assembled in `sendExecution` and IOIs in `sendIOI`. Both route through `sendMessage`, which adds configured on-behalf-of headers and sends to the current session. `toApp` records outgoing application messages.
- The automated executor processes queued orders, acknowledges them, and generates fills using instrument prices or random fallback prices. It is a simulated fill generator, not a price-time-priority matching engine. The executor and automatic IOI sender run on separate threads.
- `LogMessage` and `util` helpers interpret raw FIX fields and repeating groups using the session data dictionary for the message-detail UI. File/JDBC protocol logging is configured separately from this in-memory display.
- `fixclient` is a standalone console `SocketInitiator`, not part of the Ant build. `org.itasks.fixclient.FixClient` owns console dispatch, order tracking, execution-report processing, and session controls. Its modern QuickFIX/J API must remain separate from the acceptor's bundled legacy API.

## Repository-specific conventions

- Keep acceptor changes in the existing `edu.harvard.fas.zfeledy.fiximulator` packages and compatible with its Java 1.5 source level. Modern syntax belongs only in the Java 17 client unless upgrading the acceptor is explicitly in scope.
- Customize Ant targets in root `build.xml`. `nbproject\build-impl.xml` is generated and explicitly directs changes to `build.xml`.
- `FIXimulatorFrame.java` is paired with `FIXimulatorFrame.form`. Preserve NetBeans `GEN-BEGIN`/`GEN-END` regions and keep form/layout changes synchronized through the form editor; put behavior in the existing event handlers or core methods.
- Preserve collection/table-model callback registration when changing initialization or adding validation harnesses. Several collection mutations assume a model has already registered, and table models obtain shared state through static accessors.
- FIX status, side, type, and time-in-force values are stored as protocol characters; model getters also provide display strings. Use `getFIX...` accessors and QuickFIX field constants for outgoing messages rather than UI labels.
- Cancel and replace requests create new `Order` records and look up previous state through `OrigClOrdID`. `OrderSet.getOrder(String)` accepts simulator `OrderID` or client `ClOrdID`; preserve both identities and the original-client-ID chain.
- Order actions must update both model state and outgoing report fields, including status, leaves quantity, cumulative quantity, and average price, then notify the relevant collection/table model.
- `FIXimulatorCachedObjects` bounds the recent order, execution, IOI, and message collections (default 50). These are caches, not durable complete order histories; lookup-dependent changes must account for eviction.
- Paths are working-directory-relative. The acceptor always loads `config\FIXimulator.cfg` and `config\instruments.xml`; alternate config presets are not selected through a command-line argument. UI save operations write back to those active files.
- Simulator-specific flags use the `FIXimulator...` prefix and QuickFIX/J `SessionSettings` boolean values `Y`/`N`. Keep settings consumers, UI controls, and documented defaults consistent.
- Default connectivity is FIX 4.2 on localhost port 9878: acceptor `FIXIMULATOR` to `BANZAI`, client `BANZAI` to `FIXIMULATOR`. Automatic acknowledgement/cancel/replace flags default to `N`; accept requests in the UI or explicitly enable automation when validating.
- The acceptor's sequence state lives in root `data`; the client's lives in `fixclient\target\store`. The client currently defaults to `ResetOnLogon=Y`. Sequence-rejection scenarios require deliberately setting `ResetOnLogon=N`; console `reset` is allowed only while logged off and marks the next logon with `ResetSeqNumFlag=Y`.
