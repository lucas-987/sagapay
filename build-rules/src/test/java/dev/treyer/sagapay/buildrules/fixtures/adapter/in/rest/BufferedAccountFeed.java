package dev.treyer.sagapay.buildrules.fixtures.adapter.in.rest;

import dev.treyer.sagapay.buildrules.fixtures.application.port.in.PostAccountFeedUseCase;

public class BufferedAccountFeed implements PostAccountFeedUseCase.Feed {
    @Override
    public void post(String line) {}
}
