package edu.harvard.fas.zfeledy.fiximulator.core.marketdata.fast;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingBookSnapshot;
import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingBookSnapshot.Level;

import static org.junit.Assert.*;

public class FastMarketDataTest {
    @Test
    public void emitsSnapshotAndIncrementalMessagesFromTheCseTemplate() throws Exception {
        try (FastMarketDataEncoder encoder =
                new FastMarketDataEncoder(Path.of("config/spec/CSE/FAST_TEMPLATE.xml"))) {
            MatchingBookSnapshot book = new MatchingBookSnapshot("ABC",
                    List.of(new Level(new BigDecimal("10.25"), new BigDecimal("30"), 2)),
                    List.of(new Level(new BigDecimal("10.50"), new BigDecimal("20"), 1)));

            byte[] snapshot = encoder.encodeSnapshot("ABC", book, 1);
            byte[] incremental = encoder.encodeIncremental("ABC",
                    List.of(new FastBookDiff.Change(FastBookDiff.NEW, "0",
                            new BigDecimal("10.00"), new BigDecimal("5"), 1)), 2);

            assertTrue(snapshot.length > 0);
            assertTrue(incremental.length > 0);
            assertFalse(Arrays.equals(snapshot, incremental));
        }
    }

    @Test
    public void createsDeterministicPriceLevelChangesForBothSides() {
        MatchingBookSnapshot previous = new MatchingBookSnapshot("ABC",
                List.of(new Level(new BigDecimal("10"), new BigDecimal("5"), 1)),
                List.of(new Level(new BigDecimal("11"), new BigDecimal("4"), 1)));
        MatchingBookSnapshot current = new MatchingBookSnapshot("ABC",
                List.of(new Level(new BigDecimal("10"), new BigDecimal("3"), 1),
                        new Level(new BigDecimal("9"), new BigDecimal("2"), 1)),
                List.of());

        List<FastBookDiff.Change> changes = FastBookDiff.between(previous, current);

        assertEquals(List.of(FastBookDiff.CHANGE, FastBookDiff.NEW, FastBookDiff.DELETE),
                changes.stream().map(FastBookDiff.Change::action).toList());
        assertEquals(List.of("0", "0", "1"),
                changes.stream().map(FastBookDiff.Change::side).toList());
    }
}
