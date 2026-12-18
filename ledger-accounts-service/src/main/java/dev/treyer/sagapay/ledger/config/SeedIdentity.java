package dev.treyer.sagapay.ledger.config;

/** One entry of the manifest: an account and, when {@code login} is set, the user the identity
 * provider's realm holds under the same id. The ledger only needs the account. */
public record SeedIdentity(
        String id, String handle, String displayName, String currency, String openingBalance, boolean login) {}
