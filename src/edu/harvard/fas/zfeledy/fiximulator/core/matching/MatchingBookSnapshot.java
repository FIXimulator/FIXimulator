package edu.harvard.fas.zfeledy.fiximulator.core.matching;

import java.math.BigDecimal;
import java.util.List;

public record MatchingBookSnapshot(
        String symbol,
        List<Level> bids,
        List<Level> asks) {

    public MatchingBookSnapshot {
        bids = List.copyOf(bids);
        asks = List.copyOf(asks);
    }

    public record Level(BigDecimal price, BigDecimal quantity, int orderCount) {
    }
}
