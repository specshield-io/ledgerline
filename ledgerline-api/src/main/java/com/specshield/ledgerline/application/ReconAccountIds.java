package com.specshield.ledgerline.application;

/** Where a scenario run's fresh processor account id comes from: {@code mp_acct_} and 8 lowercase hex characters. */
@FunctionalInterface
public interface ReconAccountIds {

    String next();
}
