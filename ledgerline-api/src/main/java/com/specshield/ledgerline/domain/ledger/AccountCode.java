package com.specshield.ledgerline.domain.ledger;

/**
 * The synthetic chart of accounts (ADR 0007, D2). The codes, types and normal sides match the rows V7 seeds into
 * {@code ledger_accounts}.
 */
public enum AccountCode {
    CASH_BANK("1000", AccountType.ASSET, Side.DEBIT),
    CASH_IN_TRANSIT("1010", AccountType.ASSET, Side.DEBIT),
    PROCESSOR_RECEIVABLE("1100", AccountType.ASSET, Side.DEBIT),
    SUSPENSE("1900", AccountType.ASSET, Side.DEBIT),
    OPENING_BALANCE_EQUITY("3000", AccountType.EQUITY, Side.CREDIT),
    SALES_REVENUE("4000", AccountType.REVENUE, Side.CREDIT),
    REFUNDS_AND_CHARGEBACKS("4900", AccountType.REVENUE, Side.DEBIT),
    PROCESSOR_FEES("6000", AccountType.EXPENSE, Side.DEBIT),
    DISPUTE_FEES("6010", AccountType.EXPENSE, Side.DEBIT),
    BANK_FEES("6020", AccountType.EXPENSE, Side.DEBIT),
    RECON_WRITE_OFFS("6900", AccountType.EXPENSE, Side.DEBIT);

    private final String code;
    private final AccountType type;
    private final Side normalSide;

    AccountCode(String code, AccountType type, Side normalSide) {
        this.code = code;
        this.type = type;
        this.normalSide = normalSide;
    }

    public String code() {
        return code;
    }

    public AccountType type() {
        return type;
    }

    public Side normalSide() {
        return normalSide;
    }

    /** @throws IllegalArgumentException if no account has this code */
    public static AccountCode fromCode(String code) {
        for (AccountCode account : values()) {
            if (account.code.equals(code)) {
                return account;
            }
        }
        throw new IllegalArgumentException("unknown account code: " + code);
    }
}
