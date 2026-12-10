package edu.harvard.fas.zfeledy.fiximulator.core.marketdata.itch;

import java.util.function.Consumer;

import edu.harvard.fas.zfeledy.fiximulator.core.matching.MatchingEvent;

public final class ItchMarketDataPublisher implements Consumer<MatchingEvent> {
    private final Itch50Encoder encoder;
    private final SoupBinTcpServer server;

    public ItchMarketDataPublisher(Itch50Encoder encoder, SoupBinTcpServer server) {
        this.encoder = encoder;
        this.server = server;
    }

    @Override
    public void accept(MatchingEvent event) {
        encoder.encodeAll(event).forEach(server::publish);
    }
}
