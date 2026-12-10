package edu.harvard.fas.zfeledy.fiximulator.core.matching;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingBookSnapshot.Level;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingOrder.Side;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingOrder.TimeInForce;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingOrder.Type;

public final class MatchingEngine {
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private final Map<String, Book> books = new HashMap<>();
    private final Map<String, LiveOrder> ordersById = new HashMap<>();
    private final java.util.Set<String> knownOrderIds = new HashSet<>();
    private final List<Consumer<MatchingEvent>> listeners = new ArrayList<>();
    private long nextSequence = 1;
    private long nextPriority = 1;

    public synchronized void addListener(Consumer<MatchingEvent> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public synchronized List<MatchingEvent> submit(MatchingOrder request) {
        Objects.requireNonNull(request, "request");
        List<MatchingEvent> events = new ArrayList<>();
        if (knownOrderIds.contains(request.clientOrderId())) {
            events.add(event(MatchingEvent.Type.REJECTED, request, null,
                    request.price(), ZERO, ZERO));
            return publish(events);
        }
        knownOrderIds.add(request.clientOrderId());

        Book book = books.computeIfAbsent(request.symbol(), ignored -> new Book());
        if (request.timeInForce() == TimeInForce.FILL_OR_KILL
                && availableQuantity(book, request).compareTo(request.quantity()) < 0) {
            events.add(event(MatchingEvent.Type.EXPIRED, request, null,
                    request.price(), ZERO, request.quantity()));
            return publish(events);
        }

        LiveOrder incoming = new LiveOrder(request, nextPriority++);
        ordersById.put(request.clientOrderId(), incoming);
        events.add(event(MatchingEvent.Type.ACCEPTED, request, null,
                request.price(), ZERO, request.quantity()));
        match(book, incoming, events);

        if (incoming.leaves.signum() > 0) {
            if (request.type() == Type.MARKET
                    || request.timeInForce() == TimeInForce.IMMEDIATE_OR_CANCEL
                    || request.timeInForce() == TimeInForce.FILL_OR_KILL) {
                incoming.active = false;
                ordersById.remove(request.clientOrderId(), incoming);
                events.add(event(MatchingEvent.Type.EXPIRED, request, null,
                        request.price(), ZERO, incoming.leaves));
            } else {
                addResting(book, incoming);
                events.add(event(MatchingEvent.Type.RESTING, request, null,
                        request.price(), incoming.leaves, incoming.leaves));
            }
        } else {
            incoming.active = false;
            ordersById.remove(request.clientOrderId(), incoming);
        }
        return publish(events);
    }

    public synchronized List<MatchingEvent> cancel(String originalClientOrderId,
            String cancelClientOrderId) {
        List<MatchingEvent> events = new ArrayList<>();
        LiveOrder order = ordersById.get(originalClientOrderId);
        if (!knownOrderIds.add(cancelClientOrderId)) {
            events.add(new MatchingEvent(nextSequence++, MatchingEvent.Type.REJECTED,
                    cancelClientOrderId, originalClientOrderId, null, null, null, ZERO, ZERO));
            return publish(events);
        }

        if (order == null || !order.active) {
            events.add(new MatchingEvent(nextSequence++, MatchingEvent.Type.REJECTED,
                    cancelClientOrderId, originalClientOrderId, null, null, null, ZERO, ZERO));
            return publish(events);
        }
        order.active = false;
        Book book = books.get(order.request.symbol());
        ownSide(book, order.request.side()).remove(order);
        ordersById.remove(originalClientOrderId, order);
        events.add(new MatchingEvent(nextSequence++, MatchingEvent.Type.CANCELLED,
                cancelClientOrderId, originalClientOrderId, order.request.symbol(),
                order.request.side(), order.request.price(), ZERO, order.leaves));
        return publish(events);
    }

    public synchronized List<MatchingEvent> replace(String originalClientOrderId,
            MatchingOrder replacement) {
        Objects.requireNonNull(replacement, "replacement");
        List<MatchingEvent> events = new ArrayList<>();
        LiveOrder previous = ordersById.get(originalClientOrderId);
        if (previous == null || !previous.active
                || knownOrderIds.contains(replacement.clientOrderId())
                || !previous.request.symbol().equals(replacement.symbol())
                || previous.request.side() != replacement.side()
                || replacement.quantity().compareTo(previous.request.quantity()
                        .subtract(previous.executed)) < 0) {
            events.add(event(MatchingEvent.Type.REJECTED, replacement,
                    originalClientOrderId, replacement.price(), ZERO, ZERO));
            return publish(events);
        }
        knownOrderIds.add(replacement.clientOrderId());

        Book book = books.get(replacement.symbol());
        BigDecimal replacementLeaves = replacement.quantity()
                .subtract(previous.executed);
        if (replacement.timeInForce() == TimeInForce.FILL_OR_KILL
                && availableQuantity(book, replacement).compareTo(replacementLeaves) < 0) {
            events.add(event(MatchingEvent.Type.REJECTED, replacement,
                    originalClientOrderId, replacement.price(), ZERO, previous.leaves));
            return publish(events);
        }

        BigDecimal alreadyExecuted = previous.executed;
        remove(previous);
        previous.active = false;
        ordersById.remove(originalClientOrderId, previous);

        LiveOrder amended = new LiveOrder(replacement, nextPriority++);
        amended.executed = alreadyExecuted;
        amended.leaves = replacement.quantity().subtract(alreadyExecuted);
        ordersById.put(replacement.clientOrderId(), amended);
        events.add(event(MatchingEvent.Type.REPLACED, replacement, originalClientOrderId,
                replacement.price(), ZERO, amended.leaves));

        match(book, amended, events);
        if (amended.leaves.signum() > 0) {
            if (replacement.type() == Type.MARKET
                    || replacement.timeInForce() == TimeInForce.IMMEDIATE_OR_CANCEL
                    || replacement.timeInForce() == TimeInForce.FILL_OR_KILL) {
                amended.active = false;
                ordersById.remove(replacement.clientOrderId(), amended);
                events.add(event(MatchingEvent.Type.EXPIRED, replacement, null,
                        replacement.price(), ZERO, amended.leaves));
            } else {
                addResting(book, amended);
                events.add(event(MatchingEvent.Type.RESTING, replacement,
                        originalClientOrderId, replacement.price(),
                        amended.leaves, amended.leaves));
            }
        } else {
            amended.active = false;
            ordersById.remove(replacement.clientOrderId(), amended);
        }
        return publish(events);
    }

    public synchronized MatchingBookSnapshot snapshot(String symbol, int depth) {
        if (depth < 0) {
            throw new IllegalArgumentException("Depth cannot be negative");
        }
        Book book = books.get(symbol);
        if (book == null || depth == 0) {
            return new MatchingBookSnapshot(symbol, List.of(), List.of());
        }
        return new MatchingBookSnapshot(symbol,
                levels(book.bids, depth), levels(book.asks, depth));
    }

    private void match(Book book, LiveOrder incoming, List<MatchingEvent> events) {
        List<LiveOrder> opposing = ownSide(book,
                incoming.request.side() == Side.BUY ? Side.SELL : Side.BUY);
        while (incoming.leaves.signum() > 0 && !opposing.isEmpty()) {
            LiveOrder resting = opposing.get(0);
            if (!crosses(incoming.request, resting)) {
                break;
            }
            BigDecimal traded = incoming.leaves.min(resting.leaves);
            incoming.leaves = incoming.leaves.subtract(traded);
            incoming.executed = incoming.executed.add(traded);
            resting.leaves = resting.leaves.subtract(traded);
            resting.executed = resting.executed.add(traded);
            BigDecimal executionPrice = resting.request.price();
            events.add(event(MatchingEvent.Type.TRADE, incoming.request,
                    resting.request.clientOrderId(), executionPrice, traded,
                    incoming.leaves, true));
            events.add(event(MatchingEvent.Type.TRADE, resting.request,
                    incoming.request.clientOrderId(), executionPrice, traded, resting.leaves));

            if (resting.leaves.signum() == 0) {
                resting.active = false;
                opposing.remove(0);
                ordersById.remove(resting.request.clientOrderId(), resting);
            }
        }
    }

    private BigDecimal availableQuantity(Book book, MatchingOrder request) {
        BigDecimal available = ZERO;
        List<LiveOrder> opposing = ownSide(book,
                request.side() == Side.BUY ? Side.SELL : Side.BUY);
        for (LiveOrder resting : opposing) {
            if (!crosses(request, resting)) {
                break;
            }
            available = available.add(resting.leaves);
        }
        return available;
    }

    private static boolean crosses(MatchingOrder incoming, LiveOrder resting) {
        if (incoming.type() == Type.MARKET) {
            return true;
        }
        int compare = incoming.price().compareTo(resting.request.price());
        return incoming.side() == Side.BUY ? compare >= 0 : compare <= 0;
    }

    private void remove(LiveOrder order) {
        Book book = books.get(order.request.symbol());
        ownSide(book, order.request.side()).remove(order);
    }

    private static List<LiveOrder> ownSide(Book book, Side side) {
        return side == Side.BUY ? book.bids : book.asks;
    }

    private static void addResting(Book book, LiveOrder order) {
        List<LiveOrder> side = ownSide(book, order.request.side());
        side.add(order);
        if (order.request.side() == Side.BUY) {
            side.sort(Comparator.comparing((LiveOrder live) -> live.request.price())
                    .reversed().thenComparingLong(live -> live.priority));
        } else {
            side.sort(Comparator.comparing((LiveOrder live) -> live.request.price())
                    .thenComparingLong(live -> live.priority));
        }
    }

    private static List<Level> levels(List<LiveOrder> orders, int depth) {
        Map<BigDecimal, BigDecimal> quantities = new LinkedHashMap<>();
        Map<BigDecimal, Integer> counts = new HashMap<>();
        for (LiveOrder order : orders) {
            quantities.merge(order.request.price(), order.leaves, BigDecimal::add);
            counts.merge(order.request.price(), 1, Integer::sum);
        }
        List<Level> result = new ArrayList<>();
        quantities.forEach((price, quantity) -> {
            if (result.size() < depth) {
                result.add(new Level(price, quantity, counts.get(price)));
            }
        });
        return result;
    }

    private MatchingEvent event(MatchingEvent.Type type, MatchingOrder order,
            String relatedOrderId, BigDecimal price, BigDecimal quantity,
            BigDecimal leaves) {
        return event(type, order, relatedOrderId, price, quantity, leaves, false);
    }

    private MatchingEvent event(MatchingEvent.Type type, MatchingOrder order,
            String relatedOrderId, BigDecimal price, BigDecimal quantity,
            BigDecimal leaves, boolean aggressor) {
        return new MatchingEvent(nextSequence++, type, order.clientOrderId(),
                relatedOrderId, order.symbol(), order.side(), price, quantity, leaves,
                aggressor);
    }

    private List<MatchingEvent> publish(List<MatchingEvent> events) {
        for (MatchingEvent event : events) {
            for (Consumer<MatchingEvent> listener : List.copyOf(listeners)) {
                listener.accept(event);
            }
        }
        return List.copyOf(events);
    }

    private static final class Book {
        private final List<LiveOrder> bids = new ArrayList<>();
        private final List<LiveOrder> asks = new ArrayList<>();

    }

    private static final class LiveOrder {
        private final MatchingOrder request;
        private final long priority;
        private BigDecimal leaves;
        private BigDecimal executed = ZERO;
        private boolean active = true;

        private LiveOrder(MatchingOrder request, long priority) {
            this.request = request;
            this.priority = priority;
            this.leaves = request.quantity();
        }
    }
}
