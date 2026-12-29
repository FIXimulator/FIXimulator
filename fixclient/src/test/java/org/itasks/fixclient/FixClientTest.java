package org.itasks.fixclient;

import java.math.BigDecimal;
import java.net.ServerSocket;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import quickfix.ApplicationAdapter;
import quickfix.DefaultMessageFactory;
import quickfix.MemoryStoreFactory;
import quickfix.Message;
import quickfix.ScreenLogFactory;
import quickfix.Session;
import quickfix.SessionID;
import quickfix.SessionSettings;
import quickfix.SocketAcceptor;
import quickfix.SocketInitiator;
import quickfix.field.Side;

import static org.junit.Assert.*;

public class FixClientTest {
    @Test
    public void preservesDecimalInputsAndDisplay() {
        BigDecimal price = FixClient.parsePrice("9007199254740993.00001");
        assertEquals("9007199254740993.00001", FixClient.fmt(price));
        assertEquals("0.00001", FixClient.fmt(FixClient.parseQty("0.00001")));
        assertNull(FixClient.parsePrice("MKT"));
        }

    @Test
    public void rejectsNonFiniteAndNonPositiveInputs() {
        for (String value : new String[] {"NaN", "Infinity", "0", "-1"}) {
            assertThrows(IllegalArgumentException.class, () -> FixClient.parseQty(value));
            assertThrows(IllegalArgumentException.class, () -> FixClient.parsePrice(value));
        }
    }

    @Test
    public void sendsAndTracksExactDecimals() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        SessionID serverId = new SessionID("FIX.4.2", "SERVER", "CLIENT");
        SessionID clientId = new SessionID("FIX.4.2", "CLIENT", "SERVER");
        LinkedBlockingQueue<Message> received = new LinkedBlockingQueue<>();
        ApplicationAdapter server = new ApplicationAdapter() {
            @Override
            public void fromApp(Message message, SessionID session) {
                received.add(message);
            }
        };
        FixClient client = new FixClient();
        ScreenLogFactory quiet = new ScreenLogFactory(false, false, false);
        SocketAcceptor acceptor = new SocketAcceptor(server, new MemoryStoreFactory(),
                settings(serverId, port, true), quiet, new DefaultMessageFactory());
        SocketInitiator initiator = new SocketInitiator(client, new MemoryStoreFactory(),
                settings(clientId, port, false), quiet, new DefaultMessageFactory());
        try {
            acceptor.start();
            initiator.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (!Session.lookupSession(clientId).isLoggedOn() && System.nanoTime() < deadline) {
                Thread.sleep(25);
            }
            assertTrue("Client did not log on", Session.lookupSession(clientId).isLoggedOn());
            java.lang.reflect.Method send = FixClient.class.getDeclaredMethod("sendNewOrder",
                    char.class, String.class, BigDecimal.class, BigDecimal.class);
            send.setAccessible(true);
            BigDecimal quantity = new BigDecimal("0.00001");
            BigDecimal price = new BigDecimal("9007199254740993.00001");
            Object order = send.invoke(client, Side.BUY, "IBM", quantity, price);
            Message newOrder = received.poll(10, TimeUnit.SECONDS);
            assertNotNull(newOrder);
            assertEquals(0, quantity.compareTo(newOrder.getDecimal(38)));
            assertEquals(0, price.compareTo(newOrder.getDecimal(44)));

            java.lang.reflect.Method replace = FixClient.class.getDeclaredMethod(
                    "replace", order.getClass(), BigDecimal.class, BigDecimal.class);
            replace.setAccessible(true);
            BigDecimal replacementQty = new BigDecimal("0.00002");
            replace.invoke(client, order, replacementQty, price);
            Message replacement = received.poll(10, TimeUnit.SECONDS);
            assertNotNull(replacement);
            assertEquals(0, replacementQty.compareTo(replacement.getDecimal(38)));
            assertEquals(0, price.compareTo(replacement.getDecimal(44)));

            Message report = new Message();
            report.getHeader().setString(35, "8");
            report.setString(11, replacement.getString(11));
            report.setString(39, "1");
            report.setString(150, "1");
            report.setString(14, "0.00001");
            report.setString(151, "0.00001");
            report.setString(44, "9007199254740993.00001");
            client.fromApp(report, clientId);
            java.lang.reflect.Field trackedPrice = order.getClass().getDeclaredField("price");
            trackedPrice.setAccessible(true);
            assertEquals(price, trackedPrice.get(order));
        } finally {
            initiator.stop(true);
            acceptor.stop(true);
        }
    }

    private static SessionSettings settings(SessionID id, int port, boolean acceptor) {
        SessionSettings settings = new SessionSettings();
        settings.setString("ConnectionType", acceptor ? "acceptor" : "initiator");
        settings.setString("StartTime", "00:00:00");
        settings.setString("EndTime", "00:00:00");
        settings.setString("HeartBtInt", "5");
        settings.setString("UseDataDictionary", "N");
        settings.setString(id, "BeginString", id.getBeginString());
        settings.setString(id, "SenderCompID", id.getSenderCompID());
        settings.setString(id, "TargetCompID", id.getTargetCompID());
        settings.setString(id, acceptor ? "SocketAcceptAddress" : "SocketConnectHost", "127.0.0.1");
        settings.setString(id, acceptor ? "SocketAcceptPort" : "SocketConnectPort",
                Integer.toString(port));
        return settings;
    }
}
