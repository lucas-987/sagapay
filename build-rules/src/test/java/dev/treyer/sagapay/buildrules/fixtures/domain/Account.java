package dev.treyer.sagapay.buildrules.fixtures.domain;

public class Account {
    public enum Kind {
        CURRENT
    }

    public record Snapshot(boolean overdrawn) {}

    private String owner;

    public static Account newInstance(String owner) {
        return new Account();
    }

    public static Account from(String owner) {
        return new Account();
    }

    public static Account fromPosting(Posting posting) {
        return new Account();
    }

    public void reserve() {}

    public void requireOpen() {}

    public boolean isOpen() {
        return true;
    }

    public boolean tryPost() {
        return true;
    }

    public String getOwner() {
        return owner;
    }

    public String toPlainString() {
        return owner;
    }

    @Override
    public String toString() {
        return owner;
    }

    private void widen() {}
}
