package dev.treyer.sagapay.buildrules.fixtures.application.port.in;

interface PostPostingUseCase {
    void postPosting();
}

interface GetAccountQuery {
    String getAccount();
}

interface ReserveAccountUseCase {
    void reserveAccount();

    void register();
}

interface RegisterAccountUseCase {
    void register();
}

interface GetAccountUseCase {
    String getAccount();
}

interface RegisterAccountQuery {
    void registerAccount();
}

interface PostWidgetUseCase {
    void postWidget();
}

interface ExpireAccountUseCase {}

interface AccountReader {
    String getAccount();
}

sealed interface ReserveMoneyUseCase permits MoneyReserver {
    void reserveMoney();
}

final class MoneyReserver implements ReserveMoneyUseCase {
    @Override
    public void reserveMoney() {}
}

interface SaveAccountUseCase {
    void saveAccount();
}
