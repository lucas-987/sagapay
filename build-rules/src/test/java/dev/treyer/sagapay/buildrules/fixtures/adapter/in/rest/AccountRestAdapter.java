package dev.treyer.sagapay.buildrules.fixtures.adapter.in.rest;

import dev.treyer.sagapay.buildrules.fixtures.domain.Account;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AccountRestAdapter {
    String problemFromRuntimeException(RuntimeException e, String path) {
        return path;
    }

    String restAccountFromAccount(Account account) {
        return "";
    }

    private void widen() {}
}
