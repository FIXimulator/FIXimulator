package edu.harvard.fas.zfeledy.fiximulator.core.matching;

import java.math.BigDecimal;

public record MatchingEvent(
        long sequence,
        Type type,
        String clientOrderId,
        String relatedOrderId,
        String symbol,
        MatchingOrder.Side side,
        BigDecimal price,
        BigDecimal quantity,
        BigDecimal leavesQuantity,
        boolean aggressor) {

    public MatchingEvent(long sequence, Type type, String clientOrderId,
            String relatedOrderId, String symbol, MatchingOrder.Side side,
            BigDecimal price, BigDecimal quantity, BigDecimal leavesQuantity) {
        this(sequence, type, clientOrderId, relatedOrderId, symbol, side,
                price, quantity, leavesQuantity, false);
    }

    public enum Type {
        ACCEPTED,
        RESTING,
        REJECTED,
        TRADE,
        CANCELLED,
        REPLACED,
        EXPIRED
    }
}
