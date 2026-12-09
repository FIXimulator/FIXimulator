package edu.harvard.fas.zfeledy.fiximulator.core;

import java.time.LocalDateTime;
import java.net.ServerSocket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
import quickfix.field.Price;
import quickfix.field.Side;
import quickfix.field.Symbol;
import quickfix.field.TransactTime;
import quickfix.fix42.NewOrderSingle;

import static org.junit.Assert.*;

public class EngineUpgradeTest {
    @Test
    public void fix42OrderAndMessageDetailsRemainAvailable() throws Exception {
        NewOrderSingle message = new NewOrderSingle(new ClOrdID("test-order"),
                new HandlInst('1'), new Symbol("IBM"), new Side(Side.BUY),
                new TransactTime(LocalDateTime.of(2026, 1, 1, 12, 0)),
                new OrdType(OrdType.LIMIT));
        message.set(new OrderQty(10));
        message.set(new Price(42.5));
        message.getHeader().setString(8, "FIX.4.2");
        message.getHeader().setString(49, "CLIENT");
        message.getHeader().setString(56, "SERVER");
        message.getHeader().setInt(34, 1);
        message.getHeader().setString(52, "20260101-12:00:00");

        Order order = new Order(message);
        assertEquals("test-order", order.getClientID());
        assertEquals("IBM", order.getSymbol());
        assertEquals(10, order.getQuantity(), 0);
        assertEquals(42.5, order.getLimit(), 0);

        LogMessage log = new LogMessage(1, true,
                new SessionID("FIX.4.2", "SERVER", "CLIENT"),
                message.toString(), new DataDictionary("FIX42.xml"));
        assertEquals("NewOrderSingle", log.getMessageTypeName());
        assertTrue(log.getLogFields().stream().anyMatch(f -> f.getTag() == 11));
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
    public void fix42SessionAcknowledgesAnOrder() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        SessionSettings appSettings = new SessionSettings();
        appSettings.setBool("FIXimulatorAutoAcknowledge", true);
        LogMessageSet logs = new LogMessageSet();
        FIXimulatorApplication app = new FIXimulatorApplication(appSettings, logs);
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
            CountDownLatch acknowledged = new CountDownLatch(1);
            AtomicReference<Message> report = new AtomicReference<Message>();
            ApplicationAdapter client = new ApplicationAdapter() {
                @Override
                public void onLogon(SessionID session) {
                    loggedOn.countDown();
                }
                @Override
                public void fromApp(Message message, SessionID session) {
                    report.set(message);
                    acknowledged.countDown();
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
            NewOrderSingle message = new NewOrderSingle(new ClOrdID("integration-order"),
                    new HandlInst('1'), new Symbol("IBM"), new Side(Side.BUY),
                    new TransactTime(LocalDateTime.of(2026, 1, 1, 12, 0)),
                    new OrdType(OrdType.LIMIT));
            message.set(new OrderQty(10));
            message.set(new Price(42.5));

            assertTrue(Session.sendToTarget(message, clientId));
            assertTrue("FIX 4.2 order was not acknowledged", acknowledged.await(15, TimeUnit.SECONDS));
            assertEquals("8", report.get().getHeader().getString(35));
            assertEquals("integration-order", report.get().getString(11));
            assertEquals("0", report.get().getString(150));
            assertEquals(1, table.getRowCount());
            assertEquals("integration-order", table.getValueAt(0, 11));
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
}
