package dev.treyer.sagapay.ledger.adapter.in.seed;

import java.util.List;

/** The manifest as its schema defines it, bound by property name. */
record SeedManifest(List<SeedIdentity> identities) {}
