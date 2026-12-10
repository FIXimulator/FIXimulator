package edu.harvard.fas.zfeledy.fiximulator.core.marketdata.itch;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingEngine;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingEvent;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingOrder;

import static org.junit.Assert.*;

public class Itch50EncoderTest {
    @Test
    public void emitsAddAndSingleExecutionMessagesForMatchingEvents() {
        MatchingEngine engine = new MatchingEngine();
        List<MatchingEvent> events = new ArrayList<>();
        engine.addListener(events::add);
        engine.submit(order("resting-ask", MatchingOrder.Side.SELL,
                MatchingOrder.Type.LIMIT, "3", "12.3456"));
        engine.submit(order("market-buy", MatchingOrder.Side.BUY,
                MatchingOrder.Type.MARKET, "2", null));
        Itch50Encoder encoder = new Itch50Encoder();

        byte[] add = encoder.encode(events.get(1));
        List<byte[]> trades = events.stream()
                .filter(event -> event.type() == MatchingEvent.Type.TRADE)
                .map(encoder::encode)
                .filter(message -> message != null)
                .toList();

        assertEquals(36, add.length);
        assertEquals('A', add[0]);
        assertEquals(31, trades.get(0).length);
        assertEquals('E', trades.get(0)[0]);
        assertEquals(1, trades.size());
    }

    @Test
    public void encodesPriceAndQuantityUsingItchFixedPointAndIntegerUnits() {
        MatchingEvent event = new MatchingEvent(1, MatchingEvent.Type.RESTING,
                "order-1", null, "ABC", MatchingOrder.Side.BUY,
                new BigDecimal("12.3456"), new BigDecimal("7"),
                new BigDecimal("7"));

        byte[] message = new Itch50Encoder().encode(event);

        assertEquals(36, message.length);
        assertEquals(7, readInt(message, 20));
        assertEquals(123456, readInt(message, 32));
    }

    private static MatchingOrder order(String id, MatchingOrder.Side side,
            MatchingOrder.Type type, String quantity, String price) {
        return new MatchingOrder(id, "ABC", side, type,
                MatchingOrder.TimeInForce.DAY, new BigDecimal(quantity),
                price == null ? null : new BigDecimal(price));
    }

    private static int readInt(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xff) << 24)
                | ((bytes[offset + 1] & 0xff) << 16)
                | ((bytes[offset + 2] & 0xff) << 8)
                | (bytes[offset + 3] & 0xff);
    }
}
