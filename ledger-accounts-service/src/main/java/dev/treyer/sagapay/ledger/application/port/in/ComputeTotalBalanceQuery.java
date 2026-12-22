package dev.treyer.sagapay.ledger.application.port.in;

import java.math.BigDecimal;

/** The sum of every account's balance, read for the metrics at each scrape. */
public interface ComputeTotalBalanceQuery {
    BigDecimal computeTotalBalance();
}
