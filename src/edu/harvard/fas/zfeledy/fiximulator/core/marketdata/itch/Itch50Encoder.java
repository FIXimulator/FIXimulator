package edu.harvard.fas.zfeledy.fiximulator.core.marketdata.itch;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingEvent;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingOrder;

public final class Itch50Encoder {
    private static final int ADD_ORDER_LENGTH = 36;
    private static final int ORDER_EXECUTED_LENGTH = 31;
    private static final int ORDER_CANCEL_LENGTH = 23;
    private static final int ORDER_DELETE_LENGTH = 19;
    private static final int ORDER_REPLACE_LENGTH = 35;
    private final Map<String, Integer> stockLocates = new HashMap<>();
    private final Map<String, Long> orderReferences = new HashMap<>();
    private final Map<String, Integer> leavesByOrderId = new HashMap<>();
    private final Map<String, Long> pendingReplaceReferences = new HashMap<>();
    private int nextStockLocate = 1;
    private long nextOrderReference = 1;

    public synchronized byte[] encode(MatchingEvent event) {
        List<byte[]> messages = encodeAll(event);
        return messages.isEmpty() ? null : messages.get(0);
    }

    public synchronized List<byte[]> encodeAll(MatchingEvent event) {
        byte[] message = switch (event.type()) {
            case ACCEPTED, REJECTED -> null;
            case RESTING -> restOrder(event);
            case TRADE -> null;
            case CANCELLED -> cancel(event);
            case REPLACED -> replace(event);
            case EXPIRED -> delete(event);
        };
        if (event.type() != MatchingEvent.Type.TRADE) {
            return message == null ? List.of() : List.of(message);
        }
        return executeAll(event);
    }

    private List<byte[]> executeAll(MatchingEvent event) {
        if (!event.aggressor()) {
            return List.of();
        }
        List<byte[]> messages = new ArrayList<>();
        Long replacedReference = pendingReplaceReferences.get(event.clientOrderId());
        if (replacedReference != null && event.leavesQuantity().signum() == 0) {
            pendingReplaceReferences.remove(event.clientOrderId());
            messages.add(deleteReference(event, replacedReference));
        }
        Long restingReference = orderReferences.get(event.relatedOrderId());
        if (restingReference == null) {
            return List.copyOf(messages);
        }
        ByteBuffer message = ByteBuffer.allocate(ORDER_EXECUTED_LENGTH);
        message.put((byte) 'E');
        putHeader(message, stockLocate(event.symbol()));
        message.putLong(restingReference);
        message.putInt(shares(event.quantity()));
        message.putLong(event.sequence());

        int leaves = leavesByOrderId.get(event.relatedOrderId())
                - shares(event.quantity());
        if (leaves == 0) {
            orderReferences.remove(event.relatedOrderId());
            leavesByOrderId.remove(event.relatedOrderId());
        } else {
            leavesByOrderId.put(event.relatedOrderId(), leaves);
        }
        messages.add(message.array());
        return List.copyOf(messages);
    }

    private byte[] cancel(MatchingEvent event) {
        Long reference = orderReferences.remove(event.relatedOrderId());
        leavesByOrderId.remove(event.relatedOrderId());
        if (reference == null) {
            return null;
        }
        ByteBuffer message = ByteBuffer.allocate(ORDER_CANCEL_LENGTH);
        message.put((byte) 'X');
        putHeader(message, stockLocate(event.symbol()));
        message.putLong(reference);
        message.putInt(shares(event.leavesQuantity()));
        return message.array();
    }

    private byte[] delete(MatchingEvent event) {
        Long pendingReference = pendingReplaceReferences.remove(event.clientOrderId());
        if (pendingReference != null) {
            return deleteReference(event, pendingReference);
        }
        Long reference = orderReferences.remove(event.clientOrderId());
        leavesByOrderId.remove(event.clientOrderId());
        if (reference == null) {
            return null;
        }
        ByteBuffer message = ByteBuffer.allocate(ORDER_DELETE_LENGTH);
        message.put((byte) 'D');
        putHeader(message, stockLocate(event.symbol()));
        message.putLong(reference);
        return message.array();
    }

    private byte[] deleteReference(MatchingEvent event, long reference) {
        ByteBuffer message = ByteBuffer.allocate(ORDER_DELETE_LENGTH);
        message.put((byte) 'D');
        putHeader(message, stockLocate(event.symbol()));
        message.putLong(reference);
        return message.array();
    }

    private byte[] replace(MatchingEvent event) {
        Long oldReference = orderReferences.remove(event.relatedOrderId());
        leavesByOrderId.remove(event.relatedOrderId());
        if (oldReference == null) {
            return null;
        }
        if (event.price() == null || event.leavesQuantity().signum() == 0) {
            return deleteReference(event, oldReference);
        }
        pendingReplaceReferences.put(event.clientOrderId(), oldReference);
        return null;
    }

    private byte[] restOrder(MatchingEvent event) {
        if (event.price() == null || event.leavesQuantity().signum() == 0) {
            return null;
        }
        Long oldReference = pendingReplaceReferences.remove(event.clientOrderId());
        long newReference = nextOrderReference++;
        int leaves = shares(event.leavesQuantity());
        orderReferences.put(event.clientOrderId(), newReference);
        leavesByOrderId.put(event.clientOrderId(), leaves);
        int locate = stockLocate(event.symbol());
        if (oldReference == null) {
            ByteBuffer add = ByteBuffer.allocate(ADD_ORDER_LENGTH);
            add.put((byte) 'A');
            putHeader(add, locate);
            add.putLong(newReference);
            add.put((byte) (event.side() == MatchingOrder.Side.BUY ? 'B' : 'S'));
            add.putInt(leaves);
            putAscii(add, event.symbol(), 8);
            add.putInt(price(event));
            return add.array();
        }
        ByteBuffer message = ByteBuffer.allocate(ORDER_REPLACE_LENGTH);
        message.put((byte) 'U');
        putHeader(message, locate);
        message.putLong(oldReference);
        message.putLong(newReference);
        message.putInt(leaves);
        message.putInt(price(event));
        return message.array();
    }

    private int stockLocate(String symbol) {
        Integer locate = stockLocates.get(symbol);
        if (locate != null) {
            return locate;
        }
        if (nextStockLocate > 0xffff) {
            throw new IllegalStateException("ITCH stock-locate space is exhausted");
        }
        int assigned = nextStockLocate++;
        stockLocates.put(symbol, assigned);
        return assigned;
    }

    private static void putHeader(ByteBuffer message, int stockLocate) {
        message.putShort((short) stockLocate);
        message.putShort((short) 0);
        long timestamp = LocalTime.now(ZoneOffset.UTC).toNanoOfDay();
        for (int shift = 40; shift >= 0; shift -= 8) {
            message.put((byte) (timestamp >>> shift));
        }
    }

    private static void putAscii(ByteBuffer message, String value, int length) {
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        if (bytes.length > length || !value.equals(new String(bytes, StandardCharsets.US_ASCII))) {
            throw new IllegalArgumentException("ITCH symbol must be ASCII and at most 8 bytes");
        }
        message.put(bytes);
        for (int i = bytes.length; i < length; i++) {
            message.put((byte) ' ');
        }
    }

    private static int shares(java.math.BigDecimal quantity) {
        return quantity.intValueExact();
    }

    private static int price(MatchingEvent event) {
        return event.price().movePointRight(4).intValueExact();
    }
}
