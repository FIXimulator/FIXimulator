package edu.harvard.fas.zfeledy.fiximulator.core.marketdata.itch;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public final class SoupBinTcpServer implements AutoCloseable {
    private static final int HISTORY_LIMIT = 100_000;
    private static final int LOGIN_REQUEST_LENGTH = 47;
    private static final int LOGIN_ACCEPTED_LENGTH = 30;

    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final String sessionId;
    private final List<Connection> connections = new CopyOnWriteArrayList<>();
    private final ArrayDeque<SequencedMessage> history = new ArrayDeque<>();
    private volatile boolean running;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private long nextSequence = 1;

    public SoupBinTcpServer(String host, int port, String username,
            String password, String sessionId) {
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
        this.sessionId = sessionId;
        if (sessionId.length() > 10) {
            throw new IllegalArgumentException("SoupBinTCP session ID cannot exceed 10 characters");
        }
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        serverSocket = new ServerSocket();
        serverSocket.bind(new InetSocketAddress(host, port));
        running = true;
        acceptThread = new Thread(this::acceptConnections, "SoupBinTCP-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public int getLocalPort() {
        if (serverSocket == null) {
            throw new IllegalStateException("SoupBinTCP server has not started");
        }
        return serverSocket.getLocalPort();
    }

    public synchronized void publish(byte[] itchMessage) {
        if (itchMessage == null || itchMessage.length == 0) {
            return;
        }
        SequencedMessage message = new SequencedMessage(nextSequence++, itchMessage.clone());
        history.addLast(message);
        if (history.size() > HISTORY_LIMIT) {
            history.removeFirst();
        }
        for (Connection connection : connections) {
            try {
                connection.send('S', message.payload());
            } catch (IOException exception) {
                connection.close();
                connections.remove(connection);
            }
        }
    }

    @Override
    public synchronized void close() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException exception) {
                throw new IllegalStateException("Unable to close SoupBinTCP listener", exception);
            }
        }
        connections.forEach(Connection::close);
        connections.clear();
    }

    private void acceptConnections() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                socket.setSoTimeout(1_000);
                Thread clientThread = new Thread(() -> handle(socket),
                        "SoupBinTCP-client-" + socket.getPort());
                clientThread.setDaemon(true);
                clientThread.start();
            } catch (IOException exception) {
                if (running) {
                    close();
                }
            }
        }
    }

    private void handle(Socket socket) {
        Connection connection = null;
        try {
            connection = new Connection(socket);
            byte[] login = connection.read();
            if (!validLogin(login)) {
                connection.send('J', new byte[] {'A'});
                return;
            }
            String requestedSession = text(login, 17, 10).trim();
            if (!requestedSession.isEmpty() && !requestedSession.equals(sessionId)) {
                connection.send('J', new byte[] {'S'});
                return;
            }
            long requestedSequence = parseSequence(login, 27);
            synchronized (this) {
                long firstAvailable = history.isEmpty()
                        ? nextSequence : history.getFirst().sequence();
                if (requestedSequence == 0) {
                    requestedSequence = Math.max(firstAvailable, nextSequence - 1);
                }
                if (requestedSequence < firstAvailable || requestedSequence > nextSequence) {
                    connection.send('J', new byte[] {'S'});
                    return;
                }
                connection.send('A', loginAccepted(requestedSequence));
                connections.add(connection);
                replay(connection, requestedSequence);
            }

            while (running && !socket.isClosed()) {
                byte[] packet;
                try {
                    packet = connection.read();
                } catch (SocketTimeoutException timeout) {
                    connection.send('H', new byte[0]);
                    continue;
                }
                if (packet == null || packet.length == 0) {
                    return;
                }
                char type = (char) packet[0];
                if (type == 'O') {
                    return;
                }
                if (type == 'R' && packet.length == 1) {
                    continue;
                }
            }
        } catch (IOException exception) {
            if (running) {
                return;
            }
        } finally {
            if (connection != null) {
                connections.remove(connection);
                connection.close();
            }
        }
    }

    private void replay(Connection connection, long requestedSequence) throws IOException {
        for (SequencedMessage message : new ArrayList<>(history)) {
            if (message.sequence() >= requestedSequence) {
                connection.send('S', message.payload());
            }
        }
    }

    private boolean validLogin(byte[] packet) {
        return packet != null
                && packet.length == LOGIN_REQUEST_LENGTH
                && packet[0] == 'L'
                && text(packet, 1, 6).trim().equals(username)
                && text(packet, 7, 10).trim().equals(password);
    }

    private byte[] loginAccepted(long requestedSequence) {
        ByteBuffer response = ByteBuffer.allocate(LOGIN_ACCEPTED_LENGTH);
        response.put(padRight(sessionId, 10));
        response.put(String.format("%20d", requestedSequence)
                .getBytes(StandardCharsets.US_ASCII));
        return response.array();
    }

    private static long parseSequence(byte[] packet, int offset) throws IOException {
        try {
            return Long.parseLong(text(packet, offset, 20).trim());
        } catch (NumberFormatException exception) {
            throw new IOException("Invalid SoupBinTCP sequence number", exception);
        }
    }

    private static String text(byte[] bytes, int offset, int length) {
        return new String(bytes, offset, length, StandardCharsets.US_ASCII);
    }

    private static byte[] padRight(String value, int length) {
        if (value.length() > length) {
            throw new IllegalArgumentException("SoupBinTCP login field is too long");
        }
        return String.format("%-" + length + "s", value).getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] readFrame(BufferedInputStream input) throws IOException {
        int high = input.read();
        if (high < 0) {
            return null;
        }
        int low = input.read();
        if (low < 0) {
            throw new EOFException("Incomplete SoupBinTCP frame header");
        }
        int length = (high << 8) | low;
        if (length < 1) {
            throw new IOException("SoupBinTCP frame length must include a packet type");
        }
        byte[] packet = input.readNBytes(length);
        if (packet.length != length) {
            throw new EOFException("Incomplete SoupBinTCP frame");
        }
        return packet;
    }

    private static void writeFrame(BufferedOutputStream output,
            char type, byte[] payload) throws IOException {
        int length = payload.length + 1;
        if (length > 65535) {
            throw new IOException("SoupBinTCP frame exceeds the protocol length limit");
        }
        output.write((length >>> 8) & 0xff);
        output.write(length & 0xff);
        output.write(type);
        output.write(payload);
        output.flush();
    }

    private record SequencedMessage(long sequence, byte[] payload) {
    }

    private static final class Connection {
        private final Socket socket;
        private final BufferedInputStream input;
        private final BufferedOutputStream output;

        private Connection(Socket socket) throws IOException {
            this.socket = socket;
            this.input = new BufferedInputStream(socket.getInputStream());
            this.output = new BufferedOutputStream(socket.getOutputStream());
        }

        private byte[] read() throws IOException {
            return readFrame(input);
        }

        private synchronized void send(char type, byte[] payload) throws IOException {
            writeFrame(output, type, payload);
        }

        private void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
