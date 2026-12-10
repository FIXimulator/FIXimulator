package edu.harvard.fas.zfeledy.fiximulator.core.marketdata.itch;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

import static org.junit.Assert.*;

public class SoupBinTcpServerTest {
    @Test
    public void logsInAndReplaysSequencedItchMessages() throws Exception {
        SoupBinTcpServer server =
                new SoupBinTcpServer("127.0.0.1", 0, "QAUSER", "QAPASSWORD", "SIMQA");
        try {
            server.start();
            server.publish(new byte[] {'A', 1, 2, 3});
            try (Socket socket = new Socket("127.0.0.1", server.getLocalPort())) {
                socket.setSoTimeout(3000);
                BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
                BufferedOutputStream output = new BufferedOutputStream(socket.getOutputStream());
                writeFrame(output, 'L', loginRequest("", 1));
                assertAcceptedAndMessage(input);
            }
            try (Socket socket = new Socket("127.0.0.1", server.getLocalPort())) {
                socket.setSoTimeout(3000);
                BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
                BufferedOutputStream output = new BufferedOutputStream(socket.getOutputStream());
                writeFrame(output, 'L', loginRequest("SIMQA", 1));
                assertAcceptedAndMessage(input);
            }
        } finally {
            server.close();
        }
    }

    private static byte[] loginRequest(String session, long sequence) {
        return concat(padRight("QAUSER", 6), padRight("QAPASSWORD", 10),
                padRight(session, 10),
                String.format("%20d", sequence).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] padRight(String text, int length) {
        return String.format("%-" + length + "s", text).getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] concat(byte[]... fields) {
        int length = java.util.Arrays.stream(fields).mapToInt(field -> field.length).sum();
        byte[] result = new byte[length];
        int offset = 0;
        for (byte[] field : fields) {
            System.arraycopy(field, 0, result, offset, field.length);
            offset += field.length;
        }
        return result;
    }

    private static void assertAcceptedAndMessage(BufferedInputStream input) throws Exception {
        byte[] accepted = readFrame(input);
        assertEquals(31, accepted.length);
        assertEquals('A', accepted[0]);
        assertEquals("SIMQA", new String(accepted, 1, 10,
                StandardCharsets.US_ASCII).trim());
        assertEquals("1", new String(accepted, 11, 20,
                StandardCharsets.US_ASCII).trim());
        byte[] replayed = readFrame(input);
        assertEquals('S', replayed[0]);
        assertArrayEquals(new byte[] {'A', 1, 2, 3},
                java.util.Arrays.copyOfRange(replayed, 1, replayed.length));
    }

    private static void writeFrame(BufferedOutputStream output,
            char type, byte[] payload) throws Exception {
        int length = payload.length + 1;
        output.write((length >>> 8) & 0xff);
        output.write(length & 0xff);
        output.write(type);
        output.write(payload);
        output.flush();
    }

    private static byte[] readFrame(BufferedInputStream input) throws Exception {
        int length = (input.read() << 8) | input.read();
        return input.readNBytes(length);
    }
}
