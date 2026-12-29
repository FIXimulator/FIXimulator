package edu.harvard.fas.zfeledy.fiximulator.core;

import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.JLabel;
import org.junit.Test;
import edu.harvard.fas.zfeledy.fiximulator.ui.ExecutionTableModel;
import edu.harvard.fas.zfeledy.fiximulator.ui.MessageTableModel;
import edu.harvard.fas.zfeledy.fiximulator.ui.OrderTableModel;
import quickfix.ApplicationAdapter;
import quickfix.DataDictionary;
import quickfix.DefaultMessageFactory;
import quickfix.MemoryStoreFactory;
import quickfix.Message;
import quickfix.ScreenLogFactory;
import quickfix.SessionID;
import quickfix.Session;
import quickfix.SessionSettings;
import quickfix.SocketAcceptor;
import quickfix.SocketInitiator;
import quickfix.UnsupportedMessageType;
import quickfix.field.ClOrdID;
import quickfix.field.HandlInst;
import quickfix.field.OrdType;
import quickfix.field.OrderQty;
import quickfix.field.OrigClOrdID;
import quickfix.field.Price;
import quickfix.field.Side;
import quickfix.field.Symbol;
import quickfix.field.TransactTime;
import quickfix.fix42.NewOrderSingle;

import static org.junit.Assert.*;

public class EngineUpgradeTest {
    private static final SessionSettings APP_SETTINGS = matchingSettings();
    private static final LogMessageSet APP_LOGS = new LogMessageSet();
    private static final FIXimulatorApplication APP =
            new FIXimulatorApplication(APP_SETTINGS, APP_LOGS);

    @Test
    public void fix42OrderAndMessageDetailsRemainAvailable() throws Exception {
        NewOrderSingle message = new NewOrderSingle(new ClOrdID("test-order"),
                new HandlInst('1'), new Symbol("IBM"), new Side(Side.BUY),
                new TransactTime(LocalDateTime.of(2026, 1, 1, 12, 0)),
                new OrdType(OrdType.LIMIT));
        message.setString(OrderQty.FIELD, "0.00001");
        message.setString(Price.FIELD, "9007199254740993.01");
        message.getHeader().setString(8, "FIX.4.2");
        message.getHeader().setString(49, "CLIENT");
        message.getHeader().setString(56, "SERVER");
        message.getHeader().setInt(34, 1);
        message.getHeader().setString(52, "20260101-12:00:00");

        Order order = new Order(message);
        assertEquals("test-order", order.getClientID());
        assertEquals("IBM", order.getSymbol());
        assertDecimal("0.00001", order.getQuantity());
        assertDecimal("9007199254740993.01", order.getLimit());

        LogMessage log = new LogMessage(1, true,
                new SessionID("FIX.4.2", "SERVER", "CLIENT"),
                message.toString(), new DataDictionary("FIX42.xml"));
        assertEquals("NewOrderSingle", log.getMessageTypeName());
        assertTrue(log.getLogFields().stream().anyMatch(f -> f.getTag() == 11));
    }

    @Test
    public void preservesDecimalExecutionsForFix42AndFixt() throws Exception {
        for (String beginString : new String[] {"FIX.4.2", "FIXT.1.1"}) {
            Message request = new Message();
            request.setString(ClOrdID.FIELD, "decimal-order");
            request.setChar(Side.FIELD, Side.BUY);
            request.setString(Symbol.FIELD, "IBM");
            request.setChar(OrdType.FIELD, OrdType.LIMIT);
            request.setString(OrderQty.FIELD, "0.3");
            request.setString(Price.FIELD, "9007199254740993.01");
            Order order = Order.fromNewOrder(request);
            assertDecimal("0.3", order.getQuantity());
            assertDecimal("9007199254740993.01", order.getLimit());

            List<Message> reports = new ArrayList<>();
            FIXimulatorApplication app = new FIXimulatorApplication(
                    new SessionSettings(), new LogMessageSet()) {
                @Override
                public void sendMessage(Message message) {
                    reports.add(message);
                }
            };
            java.lang.reflect.Field currentSession =
                    FIXimulatorApplication.class.getDeclaredField("currentSession");
            currentSession.setAccessible(true);
            currentSession.set(app, new SessionID(beginString, "SERVER", "CLIENT"));

            Execution first = new Execution(order);
            first.setLastShares(new BigDecimal("0.1"));
            first.setLastPx(new BigDecimal("9007199254740993.01"));
            app.execute(first);
            Execution second = new Execution(order);
            second.setLastShares(new BigDecimal("0.1"));
            second.setLastPx(new BigDecimal("9007199254740993.03"));
            app.execute(second);
            assertDecimal("0.1", order.getOpen());
            assertDecimal("0.2", order.getExecuted());
            assertDecimal("9007199254740993.02", order.getAvgPx());
            assertDecimal("9007199254740993.03", reports.get(1).getDecimal(31));
            assertDecimal("0.2", reports.get(1).getDecimal(14));

            Execution correction = first.clone();
            correction.setLastPx(new BigDecimal("9007199254740993.05"));
            app.correct(correction);
            assertDecimal("9007199254740993.04", order.getAvgPx());
            app.bust(second);
            assertDecimal("0.2", order.getOpen());
            assertDecimal("0.1", order.getExecuted());
            assertDecimal("9007199254740993.05", order.getAvgPx());
        }
    }

    private static void assertDecimal(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }

    @Test
    public void transportFieldsRetainBoxedConstructors() throws Exception {
        quickfix.field.EncryptedPasswordMethod.class.getConstructor(Integer.class);
    }

    @Test
    public void matchingAndReplacePreserveFractionalOrderState() throws Exception {
        List<Message> reports = new ArrayList<>();
        FIXimulatorApplication app = new FIXimulatorApplication(
                matchingSettings(), new LogMessageSet()) {
            @Override
            public void sendMessage(Message message) {
                reports.add(message);
            }
        };
        java.lang.reflect.Field currentSession =
                FIXimulatorApplication.class.getDeclaredField("currentSession");
        currentSession.setAccessible(true);
        SessionID session = new SessionID("FIXT.1.1", "SERVER", "CLIENT");
        currentSession.set(app, session);
        java.lang.reflect.Field application = FIXimulator.class.getDeclaredField("application");
        application.setAccessible(true);
        Object previous = application.get(null);
        try {
            application.set(null, app);
            quickfix.fix50sp1.NewOrderSingle buy = new quickfix.fix50sp1.NewOrderSingle();
            buy.setString(ClOrdID.FIELD, "buy");
            buy.setChar(Side.FIELD, Side.BUY);
            buy.setString(Symbol.FIELD, "IBM");
            buy.setChar(OrdType.FIELD, OrdType.LIMIT);
            buy.setString(OrderQty.FIELD, "0.3");
            buy.setString(Price.FIELD, "9007199254740993.01");
            app.onMessage(buy, session);
            quickfix.fix50sp1.NewOrderSingle sell = new quickfix.fix50sp1.NewOrderSingle();
            sell.setString(ClOrdID.FIELD, "sell");
            sell.setChar(Side.FIELD, Side.SELL);
            sell.setString(Symbol.FIELD, "IBM");
            sell.setChar(OrdType.FIELD, OrdType.LIMIT);
            sell.setString(OrderQty.FIELD, "0.1");
            sell.setString(Price.FIELD, "9007199254740993.01");
            app.onMessage(sell, session);
            Order original = app.getOrders().getOrder("buy");
            assertDecimal("0.2", original.getOpen());
            assertDecimal("0.1", original.getExecuted());
            assertDecimal("9007199254740993.01", original.getAvgPx());

            quickfix.fix50sp1.OrderCancelReplaceRequest replace =
                    new quickfix.fix50sp1.OrderCancelReplaceRequest();
            replace.setString(ClOrdID.FIELD, "buy-replace");
            replace.setString(OrigClOrdID.FIELD, "buy");
            replace.setString(OrderQty.FIELD, "0.5");
            app.onMessage(replace, session);
            Order replacement = app.getOrders().getOrder("buy-replace");
            assertDecimal("0.4", replacement.getOpen());
            assertDecimal("0.1", replacement.getExecuted());
            assertDecimal("9007199254740993.01", replacement.getAvgPx());
            Message report = reports.get(reports.size() - 1);
            assertEquals("buy-replace", report.getString(ClOrdID.FIELD));
            assertDecimal("0.4", report.getDecimal(151));
            assertDecimal("0.1", report.getDecimal(14));
        } finally {
            application.set(null, previous);
        }
    }

    private static SessionSettings matchingSettings() {
        SessionSettings settings = new SessionSettings();
        settings.setBool("FIXimulatorMatchingEngine", true);
        return settings;
    }

    @Test
    public void messageCrackerStillDispatchesFix42Handlers() throws Exception {
        FIXimulatorApplication app = new FIXimulatorApplication(
                new SessionSettings(), new LogMessageSet());
        SessionID session = new SessionID("FIX.4.2", "SERVER", "CLIENT");
        app.crack(new quickfix.fix42.ExecutionReport(), session);
        try {
            app.crack(new quickfix.fix42.MarketDataRequest(), session);
            fail("Unsupported message was accepted");
        } catch (UnsupportedMessageType expected) {
            // The acceptor does not implement FIX market-data requests.
        }
    }

    @Test
    public void suppliedExchangeTransportAndApplicationDictionariesLoad() throws Exception {
        new DataDictionary("config/spec/DSE/FIXT11.xml");
        new DataDictionary("config/spec/DSE/FIX50SP1.xml");
        new DataDictionary("config/spec/CSE/FIXT11.xml");
        DataDictionary cse = new DataDictionary("config/spec/CSE/FIX50SP2.xml");
        assertEquals("OrderReference", cse.getFieldName(1040));
    }

    @Test
    public void fixT11SessionSupportsCseFix50Sp2OrderLifecycle() throws Exception {
        assertFixTOrderSession("config/spec/CSE/FIXT11.xml",
                "config/spec/CSE/FIX50SP2.xml", "9", "fixt-cse-order");
    }

    @Test
    public void fixT11SessionSupportsDseFix50Sp1OrderLifecycle() throws Exception {
        assertFixTOrderSession("config/spec/DSE/FIXT11.xml",
                "config/spec/DSE/FIX50SP1.xml", "8", "fixt-dse-order");
    }

    private void assertFixTOrderSession(String transportDictionary,
            String appDictionary, String version, String clOrdId) throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        SessionID serverId = new SessionID("FIXT.1.1", "TESTSERVER", "TESTCLIENT");
        SessionID clientId = new SessionID("FIXT.1.1", "TESTCLIENT", "TESTSERVER");
        SessionSettings serverSettings = fixTSettings(serverId, "acceptor", port,
                transportDictionary, appDictionary, version);
        SessionSettings clientSettings = fixTSettings(clientId, "initiator", port,
                transportDictionary, appDictionary, version);
        LogMessageSet logs = APP_LOGS;
        FIXimulatorApplication app = APP;
        java.lang.reflect.Field application = FIXimulator.class.getDeclaredField("application");
        java.lang.reflect.Field messages = FIXimulator.class.getDeclaredField("messages");
        application.setAccessible(true);
        messages.setAccessible(true);
        Object previousApp = application.get(null);
        Object previousMessages = messages.get(null);
        SocketAcceptor acceptor = null;
        SocketInitiator initiator = null;
        try {
            application.set(null, app);
            messages.set(null, logs);
            new OrderTableModel();
            new MessageTableModel();
            new ExecutionTableModel();
            app.addStatusCallbacks(new JLabel(), new JLabel(), new JLabel());
            CountDownLatch loggedOn = new CountDownLatch(1);
            CountDownLatch firstReport = new CountDownLatch(1);
            CountDownLatch secondReport = new CountDownLatch(1);
            CountDownLatch thirdReport = new CountDownLatch(1);
            CountDownLatch reportCount = new CountDownLatch(4);
            CountDownLatch matchingReports = new CountDownLatch(4);
            CopyOnWriteArrayList<Message> reports = new CopyOnWriteArrayList<>();
            ApplicationAdapter client = new ApplicationAdapter() {
                @Override
                public void onLogon(SessionID session) {
                    loggedOn.countDown();
                }

                @Override
                public void fromApp(Message message, SessionID session) {
                    reports.add(message);
                    if (reports.size() == 1) {
                        firstReport.countDown();
                    } else if (reports.size() == 2) {
                        secondReport.countDown();
                    } else if (reports.size() == 3) {
                        thirdReport.countDown();
                    }
                    reportCount.countDown();
                    if (reports.size() > 4) {
                        matchingReports.countDown();
                    }
                }
            };
            ScreenLogFactory quiet = new ScreenLogFactory(false, false, false);
            acceptor = new SocketAcceptor(app, new MemoryStoreFactory(), serverSettings,
                    quiet, new DefaultMessageFactory());
            initiator = new SocketInitiator(client, new MemoryStoreFactory(), clientSettings,
                    quiet, new DefaultMessageFactory());
            acceptor.start();
            initiator.start();
            assertTrue("FIXT client did not log on", loggedOn.await(15, TimeUnit.SECONDS));

            Message order = new Message();
            order.getHeader().setString(35, "D");
            order.setString(ClOrdID.FIELD, clOrdId);
            order.setChar(Side.FIELD, Side.BUY);
            order.setUtcTimeStamp(TransactTime.FIELD,
                    LocalDateTime.of(2026, 1, 1, 12, 0));
            order.setChar(OrdType.FIELD, OrdType.LIMIT);
            order.setString(Symbol.FIELD, "IBM");
            order.setDouble(OrderQty.FIELD, 10);
            order.setDouble(Price.FIELD, 42.5);
            assertTrue(Session.sendToTarget(order, clientId));
            assertTrue("FIX 5.0 SP2 order was not acknowledged",
                    firstReport.await(15, TimeUnit.SECONDS));
            assertEquals("8", reports.get(0).getHeader().getString(35));
            assertEquals("FIXT.1.1", reports.get(0).getHeader().getString(8));
            assertEquals(clOrdId, reports.get(0).getString(11));
            Order parsedOrder = FIXimulator.getApplication().getOrders()
                    .getOrder(clOrdId);
            assertNotNull(parsedOrder);
            assertEquals("side/type=" + parsedOrder.getFIXSide() + "/"
                    + parsedOrder.getFIXType() + ", symbol=" + parsedOrder.getSymbol()
                    + ", qty=" + parsedOrder.getQuantity(), Side.BUY, parsedOrder.getFIXSide());
            assertEquals("0", reports.get(0).getString(150));

            String replacedClOrdId = clOrdId + "-replace";
            Message replace = new Message();
            replace.getHeader().setString(35, "G");
            replace.setString(ClOrdID.FIELD, replacedClOrdId);
            replace.setString(OrigClOrdID.FIELD, clOrdId);
            replace.setChar(Side.FIELD, Side.BUY);
            replace.setUtcTimeStamp(TransactTime.FIELD,
                    LocalDateTime.of(2026, 1, 1, 12, 1));
            replace.setChar(OrdType.FIELD, OrdType.LIMIT);
            replace.setString(Symbol.FIELD, "IBM");
            replace.setDouble(OrderQty.FIELD, 12);
            replace.setDouble(Price.FIELD, 43);
            assertTrue(Session.sendToTarget(replace, clientId));
            assertTrue("FIX 5.0 replace was not acknowledged",
                    secondReport.await(15, TimeUnit.SECONDS));
            assertEquals("5", reports.get(1).getString(150));
            assertEquals(replacedClOrdId, reports.get(1).getString(11));

            Message cancel = new Message();
            cancel.getHeader().setString(35, "F");
            cancel.setString(ClOrdID.FIELD, clOrdId + "-cancel");
            cancel.setString(OrigClOrdID.FIELD, replacedClOrdId);
            cancel.setChar(Side.FIELD, Side.BUY);
            cancel.setUtcTimeStamp(TransactTime.FIELD,
                    LocalDateTime.of(2026, 1, 1, 12, 2));
            assertTrue(Session.sendToTarget(cancel, clientId));
            assertTrue("FIX 5.0 cancellation was not acknowledged",
                    thirdReport.await(15, TimeUnit.SECONDS));
            assertEquals("4", reports.get(2).getString(150));
            assertEquals(clOrdId + "-cancel", reports.get(2).getString(11));

            Message statusRequest = new Message();
            statusRequest.getHeader().setString(35, "H");
            statusRequest.setString(ClOrdID.FIELD, clOrdId + "-cancel");
            statusRequest.setChar(Side.FIELD, Side.BUY);
            assertTrue(Session.sendToTarget(statusRequest, clientId));
            assertTrue("FIX 5.0 OrderStatusRequest was not answered",
                    reportCount.await(15, TimeUnit.SECONDS));
            assertEquals("I", reports.get(3).getString(150));
            assertEquals("4", reports.get(3).getString(39));

            for (char side : new char[] {Side.BUY, Side.SELL}) {
                Message fractional = new Message();
                fractional.getHeader().setString(35, "D");
                fractional.setString(ClOrdID.FIELD, clOrdId + "-" + side);
                fractional.setChar(Side.FIELD, side);
                fractional.setUtcTimeStamp(TransactTime.FIELD,
                        LocalDateTime.of(2026, 1, 1, 12, 3));
                fractional.setChar(OrdType.FIELD, OrdType.LIMIT);
                fractional.setString(Symbol.FIELD, "QA" + version);
                fractional.setString(OrderQty.FIELD, side == Side.BUY ? "0.3" : "0.1");
                fractional.setString(Price.FIELD, "9007199254740993.01");
                assertTrue(Session.sendToTarget(fractional, clientId));
            }
            assertTrue("Fractional matching reports were not received",
                    matchingReports.await(15, TimeUnit.SECONDS));
            Order fractionalBuy = FIXimulator.getApplication().getOrders()
                    .getOrder(clOrdId + "-" + Side.BUY);
            assertDecimal("0.2", fractionalBuy.getOpen());
            assertDecimal("0.1", fractionalBuy.getExecuted());
            assertDecimal("9007199254740993.01", fractionalBuy.getAvgPx());
            Message trade = reports.get(6);
            assertEquals("F", trade.getString(150));
            assertDecimal("0.1", trade.getDecimal(32));
            assertDecimal("9007199254740993.01", trade.getDecimal(31));
        } finally {
            if (initiator != null) initiator.stop(true);
            if (acceptor != null) acceptor.stop(true);
            application.set(null, previousApp);
            messages.set(null, previousMessages);
        }
    }

    @Test
    public void fix42SessionAcknowledgesAnOrder() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        LogMessageSet logs = APP_LOGS;
        FIXimulatorApplication app = APP;
        java.lang.reflect.Field application = FIXimulator.class.getDeclaredField("application");
        java.lang.reflect.Field messages = FIXimulator.class.getDeclaredField("messages");
        application.setAccessible(true);
        messages.setAccessible(true);
        Object previousApp = application.get(null);
        Object previousMessages = messages.get(null);
        SocketAcceptor acceptor = null;
        SocketInitiator initiator = null;
        try {
            application.set(null, app);
            messages.set(null, logs);
            OrderTableModel table = new OrderTableModel();
            new MessageTableModel();
            new ExecutionTableModel();
            app.addStatusCallbacks(new JLabel(), new JLabel(), new JLabel());
            SessionID serverId = new SessionID("FIX.4.2", "TESTSERVER", "TESTCLIENT");
            SessionID clientId = new SessionID("FIX.4.2", "TESTCLIENT", "TESTSERVER");
            SessionSettings serverSettings = settings(serverId, "acceptor", port);
            SessionSettings clientSettings = settings(clientId, "initiator", port);
            CountDownLatch loggedOn = new CountDownLatch(1);
            CountDownLatch firstReport = new CountDownLatch(1);
            CountDownLatch reportCount = new CountDownLatch(4);
            CopyOnWriteArrayList<Message> reports = new CopyOnWriteArrayList<>();
            ApplicationAdapter client = new ApplicationAdapter() {
                @Override
                public void onLogon(SessionID session) {
                    loggedOn.countDown();
                }
                @Override
                public void fromApp(Message message, SessionID session) {
                    reports.add(message);
                    if (reports.size() == 1) {
                        firstReport.countDown();
                    }
                    reportCount.countDown();
                }
            };
            ScreenLogFactory quiet = new ScreenLogFactory(false, false, false);
            acceptor = new SocketAcceptor(app, new MemoryStoreFactory(), serverSettings,
                    quiet, new DefaultMessageFactory());
            initiator = new SocketInitiator(client, new MemoryStoreFactory(), clientSettings,
                    quiet, new DefaultMessageFactory());
            acceptor.start();
            initiator.start();
            assertTrue("FIX 4.2 client did not log on", loggedOn.await(15, TimeUnit.SECONDS));
            NewOrderSingle restingOrder = new NewOrderSingle(new ClOrdID("resting-order"),
                    new HandlInst('1'), new Symbol("IBM"), new Side(Side.BUY),
                    new TransactTime(LocalDateTime.of(2026, 1, 1, 12, 0)),
                    new OrdType(OrdType.LIMIT));
            restingOrder.set(new OrderQty(10));
            restingOrder.set(new Price(42.5));
            restingOrder.setField(new Side(Side.SELL));
            assertTrue(Session.sendToTarget(restingOrder, clientId));
            assertTrue("FIX 4.2 order was not acknowledged",
                    firstReport.await(15, TimeUnit.SECONDS));

            NewOrderSingle incomingOrder = new NewOrderSingle(new ClOrdID("incoming-order"),
                    new HandlInst('1'), new Symbol("IBM"), new Side(Side.BUY),
                    new TransactTime(LocalDateTime.of(2026, 1, 1, 12, 0)),
                    new OrdType(OrdType.LIMIT));
            incomingOrder.set(new OrderQty(4));
            incomingOrder.set(new Price(43));
            assertTrue(Session.sendToTarget(incomingOrder, clientId));
            assertTrue("FIX 4.2 matching reports were not received",
                    reportCount.await(15, TimeUnit.SECONDS));
            assertEquals(4, reports.size());
            assertEquals("resting-order", reports.get(0).getString(11));
            assertEquals("0", reports.get(0).getString(150));
            assertEquals("incoming-order", reports.get(1).getString(11));
            assertEquals("0", reports.get(1).getString(150));
            assertEquals("2", reports.get(2).getString(150));
            assertEquals("1", reports.get(3).getString(150));
            assertNotNull(FIXimulator.getApplication().getOrders()
                    .getOrder("incoming-order"));
        } finally {
            if (initiator != null) initiator.stop(true);
            if (acceptor != null) acceptor.stop(true);
            application.set(null, previousApp);
            messages.set(null, previousMessages);
        }

    }

    private static SessionSettings settings(SessionID id, String type, int port) {
        SessionSettings settings = new SessionSettings();
        settings.setString("ConnectionType", type);
        settings.setString("StartTime", "00:00:00");
        settings.setString("EndTime", "00:00:00");
        settings.setString("HeartBtInt", "5");
        settings.setString("UseDataDictionary", "Y");
        settings.setString("DataDictionary", "FIX42.xml");
        settings.setString(id, "BeginString", id.getBeginString());
        settings.setString(id, "SenderCompID", id.getSenderCompID());
        settings.setString(id, "TargetCompID", id.getTargetCompID());
        if ("acceptor".equals(type)) {
            settings.setString(id, "SocketAcceptAddress", "127.0.0.1");
            settings.setString(id, "SocketAcceptPort", Integer.toString(port));
        } else {
            settings.setString(id, "SocketConnectHost", "127.0.0.1");
            settings.setString(id, "SocketConnectPort", Integer.toString(port));
            settings.setString(id, "ReconnectInterval", "1");
        }
        return settings;
    }

    private static SessionSettings fixTSettings(SessionID id, String type, int port,
            String transportDictionary, String appDictionary, String applVerId) {
        SessionSettings settings = new SessionSettings();
        settings.setString("ConnectionType", type);
        settings.setString("StartTime", "00:00:00");
        settings.setString("EndTime", "00:00:00");
        settings.setString("HeartBtInt", "5");
        settings.setString("UseDataDictionary", "Y");
        settings.setString("TransportDataDictionary", transportDictionary);
        settings.setString("AppDataDictionary", appDictionary);
        settings.setString("DefaultApplVerID", applVerId);
        settings.setString(id, "BeginString", id.getBeginString());
        settings.setString(id, "SenderCompID", id.getSenderCompID());
        settings.setString(id, "TargetCompID", id.getTargetCompID());
        if ("acceptor".equals(type)) {
            settings.setString(id, "SocketAcceptAddress", "127.0.0.1");
            settings.setString(id, "SocketAcceptPort", Integer.toString(port));
        } else {
            settings.setString(id, "SocketConnectHost", "127.0.0.1");
            settings.setString(id, "SocketConnectPort", Integer.toString(port));
            settings.setString(id, "ReconnectInterval", "1");
        }
        return settings;
    }
}
