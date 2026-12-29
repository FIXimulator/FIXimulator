package edu.harvard.fas.zfeledy.fiximulator.core;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import quickfix.ApplicationAdapter;
import quickfix.DefaultMessageFactory;
import quickfix.MemoryStoreFactory;
import quickfix.ScreenLogFactory;
import quickfix.SessionID;
import quickfix.SessionSettings;
import quickfix.SocketAcceptor;
import quickfix.SocketInitiator;

import static org.junit.Assert.*;

public class DseMutualTlsTest {
    private static final String TEST_PASSWORD = "test-only-password";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void profileRequiresTrustedClientCertificate() throws Exception {
        Path dir = temporaryFolder.getRoot().toPath();
        Path server = createKeyStore(dir, "server");
        Path client = createKeyStore(dir, "client");
        Path untrusted = createKeyStore(dir, "untrusted");
        Path clientTrust = trust(dir, server, "server", "client-trust");
        Path serverTrust = trust(dir, client, "client", "server-trust");

        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        SessionSettings serverSettings =
                new SessionSettings("config/FIXimulator_DSE_FIX50SP1_MTLS.cfg");
        assertTrue(serverSettings.getBool("SocketUseSSL"));
        assertTrue(serverSettings.getBool("NeedClientAuth"));
        assertEquals("127.0.0.1", serverSettings.getString("SocketAcceptAddress"));
        serverSettings.setString("SocketAcceptPort", Integer.toString(port));
        configureStores(serverSettings, server, serverTrust);
        ScreenLogFactory quiet = new ScreenLogFactory(false, false, false);
        SocketAcceptor acceptor = new SocketAcceptor(new ApplicationAdapter(),
                new MemoryStoreFactory(), serverSettings, quiet, new DefaultMessageFactory());
        SocketInitiator initiator = null;
        try {
            acceptor.start();
            CountDownLatch loggedOn = new CountDownLatch(1);
            ApplicationAdapter clientApp = new ApplicationAdapter() {
                @Override
                public void onLogon(SessionID sessionID) {
                    loggedOn.countDown();
                }
            };
            SessionSettings clientSettings = new SessionSettings();
            clientSettings.setString("ConnectionType", "initiator");
            clientSettings.setString("BeginString", "FIXT.1.1");
            clientSettings.setString("DefaultApplVerID", "8");
            clientSettings.setString("StartTime", "00:00:00");
            clientSettings.setString("EndTime", "00:00:00");
            clientSettings.setString("HeartBtInt", "30");
            clientSettings.setString("SocketConnectHost", "127.0.0.1");
            clientSettings.setString("SocketConnectPort", Integer.toString(port));
            clientSettings.setString("SocketUseSSL", "Y");
            clientSettings.setString("EnabledProtocols", "TLSv1.2");
            configureStores(clientSettings, client, clientTrust);
            SessionID clientId = new SessionID("FIXT.1.1", "BROKER_QA", "DSE_QA");
            clientSettings.setString(clientId, "BeginString", clientId.getBeginString());
            clientSettings.setString(clientId, "SenderCompID", clientId.getSenderCompID());
            clientSettings.setString(clientId, "TargetCompID", clientId.getTargetCompID());
            initiator = new SocketInitiator(clientApp, new MemoryStoreFactory(),
                    clientSettings, quiet, new DefaultMessageFactory());
            initiator.start();
            assertTrue("Trusted client did not log on", loggedOn.await(15, TimeUnit.SECONDS));
            initiator.stop(true);
            initiator = null;

            assertRejected(port, clientTrust, null);
            assertRejected(port, clientTrust, untrusted);
        } finally {
            if (initiator != null) initiator.stop(true);
            acceptor.stop(true);
        }
    }

    private static void configureStores(SessionSettings settings, Path keyStore, Path trustStore) {
        settings.setString("SocketKeyStore", keyStore.toString());
        settings.setString("SocketKeyStorePassword", TEST_PASSWORD);
        settings.setString("KeyStoreType", "PKCS12");
        settings.setString("SocketTrustStore", trustStore.toString());
        settings.setString("SocketTrustStorePassword", TEST_PASSWORD);
        settings.setString("TrustStoreType", "PKCS12");
    }

    private static void assertRejected(int port, Path trustStore, Path keyStore) throws Exception {
        KeyStore trust = load(trustStore);
        TrustManagerFactory trustFactory =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustFactory.init(trust);
        KeyManager[] keys = null;
        if (keyStore != null) {
            KeyManagerFactory keyFactory =
                    KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keyFactory.init(load(keyStore), TEST_PASSWORD.toCharArray());
            keys = keyFactory.getKeyManagers();
        }
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys, trustFactory.getTrustManagers(), null);
        try (SSLSocket socket = (SSLSocket) context.getSocketFactory()
                .createSocket("127.0.0.1", port)) {
            socket.setEnabledProtocols(new String[] {"TLSv1.2"});
            socket.setSoTimeout(5000);
            try {
                socket.startHandshake();
                socket.getOutputStream().write(1);
                assertEquals("Unauthenticated client was not disconnected",
                        -1, socket.getInputStream().read());
            } catch (SocketTimeoutException ex) {
                fail("Unauthenticated client remained connected");
            } catch (IOException expected) {
                // TLS handshake rejection is reported as an I/O failure.
            }
        }
    }

    private static KeyStore load(Path file) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (java.io.InputStream input = Files.newInputStream(file)) {
            store.load(input, TEST_PASSWORD.toCharArray());
        }
        return store;
    }

    private static Path createKeyStore(Path dir, String alias) throws Exception {
        Path store = dir.resolve(alias + ".p12");
        keytool("-genkeypair", "-alias", alias, "-dname", "CN=" + alias,
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                "-storetype", "PKCS12", "-keystore", store.toString(),
                "-storepass", TEST_PASSWORD, "-keypass", TEST_PASSWORD);
        return store;
    }

    private static Path trust(Path dir, Path source, String alias, String name)
            throws Exception {
        Path certificate = dir.resolve(alias + ".cer");
        Path trustStore = dir.resolve(name + ".p12");
        keytool("-exportcert", "-alias", alias, "-keystore", source.toString(),
                "-storepass", TEST_PASSWORD, "-file", certificate.toString());
        keytool("-importcert", "-noprompt", "-alias", alias, "-file", certificate.toString(),
                "-storetype", "PKCS12", "-keystore", trustStore.toString(),
                "-storepass", TEST_PASSWORD);
        return trustStore;
    }

    private static void keytool(String... arguments) throws Exception {
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
        java.util.Collections.addAll(command, arguments);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
        assertEquals("keytool failed: " + output, 0, process.waitFor());
    }
}
