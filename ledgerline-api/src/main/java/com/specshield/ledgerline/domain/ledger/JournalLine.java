package com.specshield.ledgerline.domain.ledger;

import com.specshield.ledgerline.domain.Money;
import java.util.Objects;

/**
 * One line of a journal entry. The amount is always positive; {@link #side()} says which way it moves the account.
 * {@link Money} already rejects negative amounts and currencies other than USD.
 */
public record JournalLine(AccountCode account, Side side, Money amount) {

    public JournalLine {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(amount, "amount");
        if (amount.isZero()) {
            throw new IllegalArgumentException("a journal line must not be zero (" + account.code() + ")");
        }
    }

    public static JournalLine debit(AccountCode account, Money amount) {
        return new JournalLine(account, Side.DEBIT, amount);
    }

    public static JournalLine credit(AccountCode account, Money amount) {
        return new JournalLine(account, Side.CREDIT, amount);
    }

    /** The same amount on the same account, on the other side. */
    public JournalLine mirrored() {
        return new JournalLine(account, side.opposite(), amount);
    }
}
