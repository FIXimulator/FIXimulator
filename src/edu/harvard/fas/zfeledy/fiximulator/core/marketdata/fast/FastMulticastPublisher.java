package edu.harvard.fas.zfeledy.fiximulator.core.marketdata.fast;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingBookSnapshot;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingEngine;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingEvent;

public final class FastMulticastPublisher implements Consumer<MatchingEvent>, AutoCloseable {
    private final MatchingEngine matchingEngine;
    private final FastMarketDataEncoder encoder;
    private final InetAddress group;
    private final int port;
    private final int depth;
    private final DatagramSocket socket;
    private final Map<String, MatchingBookSnapshot> previousBooks = new HashMap<>();
    private int sequence;

    public FastMulticastPublisher(MatchingEngine matchingEngine, Path templatePath,
            String multicastAddress, int port, int depth) throws IOException {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("FAST multicast port must be between 1 and 65535");
        }
        if (depth < 1) {
            throw new IllegalArgumentException("FAST market depth must be positive");
        }
        this.matchingEngine = matchingEngine;
        this.encoder = new FastMarketDataEncoder(templatePath);
        this.group = InetAddress.getByName(multicastAddress);
        if (!group.isMulticastAddress()) {
            throw new IllegalArgumentException("FAST address must be a multicast group");
        }
        this.port = port;
        this.depth = depth;
        this.socket = new DatagramSocket();
    }

    @Override
    public synchronized void accept(MatchingEvent event) {
        if (event.symbol() == null) {
            return;
        }
        MatchingBookSnapshot current = matchingEngine.snapshot(event.symbol(), depth);
        MatchingBookSnapshot previous = previousBooks.put(event.symbol(), current);
        byte[] encoded;
        if (previous == null) {
            encoded = encoder.encodeSnapshot(event.symbol(), current, nextSequence());
        } else {
            var changes = FastBookDiff.between(previous, current);
            if (changes.isEmpty()) {
                return;
            }
            encoded = encoder.encodeIncremental(event.symbol(), changes, nextSequence());
        }
        if (encoded.length > 65507) {
            throw new IllegalStateException("FAST datagram exceeds the UDP payload limit");
        }
        try {
            socket.send(new DatagramPacket(encoded, encoded.length, group, port));
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to publish FAST market data", exception);
        }
    }

    @Override
    public void close() {
        socket.close();
        encoder.close();
    }

    private int nextSequence() {
        if (sequence == Integer.MAX_VALUE) {
            throw new IllegalStateException("FAST application sequence is exhausted");
        }
        return ++sequence;
    }
}
