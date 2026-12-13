package dev.treyer.sagapay.buildrules.fixtures.adapter.in.rest;

import dev.treyer.sagapay.buildrules.fixtures.domain.Account;
import org.springframework.core.convert.converter.Converter;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AccountController {}

class Conversions {
    String toRestAccount(Account account) {
        return "";
    }

    String problemFromAccount(RuntimeException e) {
        return "";
    }

    String accountFrom(Account account) {
        return "";
    }

    private String toPlainString(Account account) {
        return "";
    }
}

class Predicates {
    private boolean matches() {
        return true;
    }
}

class VagueSweep {
    void sweepAccounts() {}
}

class OverloadedOverrides implements Converter<String, Boolean> {
    @Override
    public Boolean convert(String source) {
        return true;
    }

    Boolean convert(Integer source) {
        return true;
    }

    Boolean convert(String source, Integer fallback) {
        return true;
    }
}

class Overrides implements Converter<String, Boolean> {
    @Override
    public Boolean convert(String source) {
        return true;
    }

    @Override
    public boolean equals(Object other) {
        return false;
    }

    @Override
    public int hashCode() {
        return 0;
    }
}
