package edu.harvard.fas.zfeledy.fiximulator.core.marketdata.fast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

import org.openfast.GroupValue;
import org.openfast.Message;
import org.openfast.MessageOutputStream;
import org.openfast.SequenceValue;
import org.openfast.template.MessageTemplate;
import org.openfast.template.Sequence;
import org.openfast.template.loader.XMLMessageTemplateLoader;

import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingBookSnapshot;

public final class FastMarketDataEncoder implements AutoCloseable {
    private static final int SNAPSHOT_TEMPLATE_ID = 18;
    private static final int INCREMENTAL_TEMPLATE_ID = 20;
    private static final DateTimeFormatter SENDING_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

    private final MessageTemplate snapshotTemplate;
    private final MessageTemplate incrementalTemplate;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private final MessageOutputStream output = new MessageOutputStream(buffer);

    public FastMarketDataEncoder(Path templatePath) throws IOException {
        XMLMessageTemplateLoader loader = new XMLMessageTemplateLoader();
        try (InputStream template = Files.newInputStream(templatePath)) {
            loader.load(template);
        }
        snapshotTemplate = requireTemplate(loader, "MarketDataSnapshot");
        incrementalTemplate = requireTemplate(loader, "MDIncrementalRefresh");
        output.registerTemplate(SNAPSHOT_TEMPLATE_ID, snapshotTemplate);
        output.registerTemplate(INCREMENTAL_TEMPLATE_ID, incrementalTemplate);
    }

    public synchronized byte[] encodeSnapshot(String symbol,
            MatchingBookSnapshot snapshot, int sequence) {
        Message message = new Message(snapshotTemplate);
        message.setString("SendingTime", SENDING_TIME.format(Instant.now()));
        message.setString("AppID", "FIXIMULATOR");
        message.setString("Symbol", symbol);
        message.setInteger("RptSeq", sequence);

        Sequence entries = snapshotTemplate.getSequence("SnapshotMDEntries");
        SequenceValue values = new SequenceValue(entries);
        addLevels(values, entries, symbol, snapshot.bids(), "0");
        addLevels(values, entries, symbol, snapshot.asks(), "1");
        message.setFieldValue("SnapshotMDEntries", values);
        return encode(message);
    }

    public synchronized byte[] encodeIncremental(String symbol,
            List<FastBookDiff.Change> changes, int sequence) {
        Message message = new Message(incrementalTemplate);
        message.setString("SendingTime", SENDING_TIME.format(Instant.now()));
        message.setString("AppID", "FIXIMULATOR");
        message.setInteger("ApplSeqNum", sequence);

        Sequence entries = incrementalTemplate.getSequence("IncRefMDEntries");
        SequenceValue values = new SequenceValue(entries);
        for (FastBookDiff.Change change : changes) {
            GroupValue entry = new GroupValue(entries.getGroup());
            entry.setInteger("MDUpdateAction", change.action());
            entry.setString("MDEntryType", change.side());
            entry.setString("MDEntryID", FastBookDiff.entryId(symbol, change.side(), change.price()));
            entry.setString("Symbol", symbol);
            entry.setDecimal("MDEntryPx", change.price());
            if (change.action() != FastBookDiff.DELETE) {
                entry.setDecimal("MDEntrySize", change.quantity());
                entry.setInteger("NumberOfOrders", change.orderCount());
            }
            entry.setInteger("RptSeq", sequence);
            values.add(entry);
        }
        message.setFieldValue("IncRefMDEntries", values);
        return encode(message);
    }

    @Override
    public void close() {
        output.close();
    }

    private byte[] encode(Message message) {
        buffer.reset();
        output.writeMessage(message);
        return buffer.toByteArray();
    }

    private static void addLevels(SequenceValue values, Sequence entries,
            String symbol, List<MatchingBookSnapshot.Level> levels, String side) {
        int position = 1;
        for (MatchingBookSnapshot.Level level : levels) {
            GroupValue entry = new GroupValue(entries.getGroup());
            entry.setString("MDEntryType", side);
            entry.setString("MDEntryID", FastBookDiff.entryId(symbol, side, level.price()));
            entry.setDecimal("MDEntryPx", level.price());
            entry.setDecimal("MDEntrySize", level.quantity());
            entry.setInteger("NumberOfOrders", level.orderCount());
            entry.setInteger("MDEntryPositionNo", position++);
            values.add(entry);
        }
    }

    private static MessageTemplate requireTemplate(XMLMessageTemplateLoader loader,
            String name) {
        MessageTemplate template = loader.getTemplateRegistry().get(name);
        if (template == null) {
            throw new IllegalArgumentException("FAST template is missing " + name);
        }
        return template;
    }
}
