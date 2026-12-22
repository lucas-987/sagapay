package dev.treyer.sagapay.buildrules.fixtures.application.port.in;

public interface PostAccountFeedUseCase {

    interface Feed {
        void post(String line);
    }

    void postAccountFeed(Feed feed);
}
