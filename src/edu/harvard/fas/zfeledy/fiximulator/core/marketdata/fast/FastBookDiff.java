package edu.harvard.fas.zfeledy.fiximulator.core.marketdata.fast;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingBookSnapshot;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingBookSnapshot.Level;

public final class FastBookDiff {
    public static final int NEW = 0;
    public static final int CHANGE = 1;
    public static final int DELETE = 2;

    private FastBookDiff() {
    }

    public static List<Change> between(MatchingBookSnapshot previous,
            MatchingBookSnapshot current) {
        Map<Key, Level> oldLevels = levels(previous);
        Map<Key, Level> newLevels = levels(current);
        List<Change> changes = new ArrayList<>();

        newLevels.forEach((key, level) -> {
            Level old = oldLevels.get(key);
            if (old == null) {
                changes.add(new Change(NEW, key.side(), key.price(),
                        level.quantity(), level.orderCount()));
            } else if (!old.equals(level)) {
                changes.add(new Change(CHANGE, key.side(), key.price(),
                        level.quantity(), level.orderCount()));
            }
        });
        oldLevels.forEach((key, level) -> {
            if (!newLevels.containsKey(key)) {
                changes.add(new Change(DELETE, key.side(), key.price(),
                        BigDecimal.ZERO, 0));
            }
        });
        return List.copyOf(changes);
    }

    public static String entryId(String symbol, String side, BigDecimal price) {
        return symbol + ":" + side + ":" + price.stripTrailingZeros().toPlainString();
    }

    private static Map<Key, Level> levels(MatchingBookSnapshot snapshot) {
        Map<Key, Level> result = new LinkedHashMap<>();
        snapshot.bids().forEach(level -> result.put(new Key("0", level.price()), level));
        snapshot.asks().forEach(level -> result.put(new Key("1", level.price()), level));
        return result;
    }

    public record Change(int action, String side, BigDecimal price,
            BigDecimal quantity, int orderCount) {
        public Change {
            if (action < NEW || action > DELETE) {
                throw new IllegalArgumentException("Unsupported FAST update action: " + action);
            }
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(price, "price");
            Objects.requireNonNull(quantity, "quantity");
        }
    }

    private record Key(String side, BigDecimal price) {
    }
}
