package edu.harvard.fas.zfeledy.fiximulator.core.matching;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

import static edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingEvent.Type.*;
import static edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingOrder.Side.*;
import static edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingOrder.TimeInForce.*;
import static edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingOrder.Type.*;
import static org.junit.Assert.*;

public class MatchingEngineTest {
    @Test
    public void crossesAtRestingPriceAndHonorsPriceThenTimePriority() {
        MatchingEngine engine = new MatchingEngine();
        engine.submit(order("ask-one", SELL, LIMIT, DAY, "5", "101"));
        engine.submit(order("ask-two", SELL, LIMIT, DAY, "5", "100"));
        engine.submit(order("ask-three", SELL, LIMIT, DAY, "5", "100"));

        List<MatchingEvent> events = engine.submit(
                order("buy", BUY, MARKET, DAY, "12", null));

        List<MatchingEvent> fills = events.stream().filter(event -> event.type() == TRADE).toList();
        assertEquals(6, fills.size());
        assertEquals("ask-two", fills.get(0).relatedOrderId());
        assertEquals("ask-three", fills.get(2).relatedOrderId());
        assertEquals("ask-one", fills.get(4).relatedOrderId());
        assertDecimal("100", fills.get(0).price());
        assertDecimal("101", fills.get(4).price());
        assertDecimal("3", events.get(events.size() - 1).leavesQuantity());
    }

    @Test
    public void supportsPartialFillsAndAggregatedSnapshots() {
        MatchingEngine engine = new MatchingEngine();
        engine.submit(order("bid-one", BUY, LIMIT, DAY, "4", "99"));
        engine.submit(order("bid-two", BUY, LIMIT, DAY, "6", "99.00"));
        List<MatchingEvent> events = engine.submit(
                order("sell", SELL, LIMIT, IMMEDIATE_OR_CANCEL, "7", "99"));

        assertEquals(4, events.stream().filter(event -> event.type() == TRADE).count());
        MatchingBookSnapshot.Level bid = engine.snapshot("ABC", 5).bids().get(0);
        assertDecimal("3", bid.quantity());
        assertEquals(1, bid.orderCount());
        assertTrue(engine.snapshot("ABC", 5).asks().isEmpty());
    }

    @Test
    public void fillOrKillIsAtomicWhenDisplayedLiquidityIsInsufficient() {
        MatchingEngine engine = new MatchingEngine();
        engine.submit(order("ask", SELL, LIMIT, DAY, "4", "100"));

        List<MatchingEvent> events = engine.submit(
                order("fok", BUY, MARKET, FILL_OR_KILL, "5", null));

        assertEquals(List.of(EXPIRED), events.stream().map(MatchingEvent::type).toList());
        assertDecimal("4", engine.snapshot("ABC", 1).asks().get(0).quantity());
    }

    @Test
    public void immediateOrCancelExpiresOnlyUnfilledRemainder() {
        MatchingEngine engine = new MatchingEngine();
        engine.submit(order("ask", SELL, LIMIT, DAY, "2", "100"));

        List<MatchingEvent> events = engine.submit(
                order("ioc", BUY, LIMIT, IMMEDIATE_OR_CANCEL, "5", "101"));

        assertEquals(List.of(ACCEPTED, TRADE, TRADE, EXPIRED),
                events.stream().map(MatchingEvent::type).toList());
        assertDecimal("3", events.get(events.size() - 1).leavesQuantity());
    }

    @Test
    public void cancellationAndReplaceMaintainOrderIdentityAndPriorityRules() {
        MatchingEngine engine = new MatchingEngine();
        engine.submit(order("ask-first", SELL, LIMIT, DAY, "2", "100"));
        engine.submit(order("ask-second", SELL, LIMIT, DAY, "2", "100"));
        engine.submit(order("ask-third", SELL, LIMIT, DAY, "1", "100"));

        assertEquals(CANCELLED, engine.cancel("ask-first", "cancel-first").get(0).type());
        List<MatchingEvent> replaced = engine.replace("ask-second",
                order("ask-replaced", SELL, LIMIT, DAY, "3", "100"));
        assertEquals(REPLACED, replaced.get(0).type());
        List<MatchingEvent> trades = engine.submit(
                order("buy", BUY, LIMIT, DAY, "2", "100")).stream()
                .filter(event -> event.type() == TRADE && "buy".equals(event.clientOrderId()))
                .toList();
        assertEquals("ask-third", trades.get(0).relatedOrderId());
        assertEquals("ask-replaced", trades.get(1).relatedOrderId());
    }

    @Test
    public void publishesSequencedEventsAndRejectsReusedClientIds() {
        MatchingEngine engine = new MatchingEngine();
        List<MatchingEvent> published = new ArrayList<>();
        engine.addListener(published::add);
        engine.submit(order("same-id", BUY, LIMIT, DAY, "1", "99"));
        List<MatchingEvent> duplicate = engine.submit(
                order("same-id", BUY, LIMIT, DAY, "1", "98"));

        assertEquals(REJECTED, duplicate.get(0).type());
        assertEquals(3, published.size());
        assertTrue(published.get(0).sequence() < published.get(1).sequence());
        assertEquals(List.of(ACCEPTED, RESTING, REJECTED),
                published.stream().map(MatchingEvent::type).toList());
    }

    private static MatchingOrder order(String id, MatchingOrder.Side side,
            MatchingOrder.Type type, MatchingOrder.TimeInForce tif, String qty, String px) {
        return new MatchingOrder(id, "ABC", side, type, tif,
                new BigDecimal(qty), px == null ? null : new BigDecimal(px));
    }

    private static void assertDecimal(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }
}
