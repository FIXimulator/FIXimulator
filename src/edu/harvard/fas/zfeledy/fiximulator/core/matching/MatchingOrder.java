package edu.harvard.fas.zfeledy.fiximulator.core.matching;

import java.math.BigDecimal;

public record MatchingOrder(
        String clientOrderId,
        String symbol,
        Side side,
        Type type,
        TimeInForce timeInForce,
        BigDecimal quantity,
        BigDecimal price) {

    public MatchingOrder {
        if (clientOrderId == null || clientOrderId.isBlank()) {
            throw new IllegalArgumentException("Client order ID is required");
        }
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("Symbol is required");
        }
        if (side == null || type == null || timeInForce == null) {
            throw new IllegalArgumentException("Side, type and time in force are required");
        }
        if (quantity == null || quantity.signum() <= 0) {
            throw new IllegalArgumentException("Quantity must be positive");
        }
        if (type == Type.LIMIT && (price == null || price.signum() <= 0)) {
            throw new IllegalArgumentException("Limit orders require a positive price");
        }
        quantity = quantity.stripTrailingZeros();
        if (price != null) {
            price = price.stripTrailingZeros();
        }
    }

    public enum Side {
        BUY,
        SELL
    }

    public enum Type {
        MARKET,
        LIMIT
    }

    public enum TimeInForce {
        DAY,
        GOOD_TILL_CANCEL,
        IMMEDIATE_OR_CANCEL,
        FILL_OR_KILL
    }
}
