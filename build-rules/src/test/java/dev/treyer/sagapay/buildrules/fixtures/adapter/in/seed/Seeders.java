package dev.treyer.sagapay.buildrules.fixtures.adapter.in.seed;

import org.springframework.boot.CommandLineRunner;

class AccountSeeder implements CommandLineRunner {
    record SeedAccount(String owner) {}

    @Override
    public void run(String... args) {}
}

class AccountLoader implements CommandLineRunner {
    @Override
    public void run(String... args) {}
}

/** Reads the seed's input for the seeder: not a seeder itself. */
class AccountManifestReader {}
