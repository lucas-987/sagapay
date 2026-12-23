package dev.treyer.sagapay.buildrules.metrics.fixtures.application.service;

import io.micrometer.core.annotation.Timed;

public class AccountService {

    @Timed
    public void registerAccount() {}
}
