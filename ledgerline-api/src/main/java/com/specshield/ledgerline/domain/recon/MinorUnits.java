package com.specshield.ledgerline.domain.recon;

import java.util.regex.Pattern;

/**
 * Signed decimal major units to and from {@code long} minor units (cents), with integer arithmetic only. {@code "49.99"}
 * is 4999, {@code "0.5"} is 50, {@code "12"} is 1200 and {@code "-20.00"} is -2000.
 */
public final class MinorUnits {

    private static final Pattern DECIMAL = Pattern.compile("[+-]?[0-9]+(\\.[0-9]+)?");

    private MinorUnits() {}

    /**
     * @throws IllegalArgumentException if the value is blank, not a decimal or has more than 2 decimal places
     * @throws ArithmeticException if the value does not fit in a {@code long}
     */
    public static long parse(String decimal) {
        if (decimal == null || decimal.isBlank()) {
            throw new IllegalArgumentException("amount is blank");
        }
        String s = decimal.strip();
        if (!DECIMAL.matcher(s).matches()) {
            throw new IllegalArgumentException("not a decimal amount: " + decimal);
        }
        boolean negative = s.startsWith("-");
        String[] parts = s.replaceFirst("^[+-]", "").split("\\.", -1);
        String whole = parts[0];
        String fraction = parts.length > 1 ? parts[1] : "";
        if (fraction.length() > 2) {
            throw new IllegalArgumentException("more than 2 decimal places: " + decimal);
        }
        long cents = Math.multiplyExact(digits(whole), 100L);
        long fractionCents = digits(fraction.isEmpty() ? "0" : fraction) * (fraction.length() == 1 ? 10 : 1);
        long magnitude = Math.addExact(cents, fractionCents);
        return negative ? Math.negateExact(magnitude) : magnitude;
    }

    /** Always two decimal places: -2000 is {@code "-20.00"}, 5 is {@code "0.05"}. */
    public static String format(long minor) {
        long whole = Math.abs(minor / 100);
        long cents = Math.abs(minor % 100);
        return (minor < 0 ? "-" : "") + whole + "." + (cents < 10 ? "0" : "") + cents;
    }

    /**
     * US dollars for people: thousands separators, two decimals, a leading minus. 123456 is {@code "$1,234.56"},
     * -5 is {@code "-$0.05"}. Locale-independent.
     */
    public static String usd(long minor) {
        long whole = Math.abs(minor / 100);
        long cents = Math.abs(minor % 100);
        String digits = Long.toString(whole);
        StringBuilder grouped = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0 && (digits.length() - i) % 3 == 0) {
                grouped.append(',');
            }
            grouped.append(digits.charAt(i));
        }
        return (minor < 0 ? "-$" : "$") + grouped + "." + (cents < 10 ? "0" : "") + cents;
    }

    /** Basis points as a percentage with two decimals: 9375 is {@code "93.75%"}, 5 is {@code "0.05%"}. */
    public static String percent(long basisPoints) {
        long whole = Math.abs(basisPoints / 100);
        long rest = Math.abs(basisPoints % 100);
        return (basisPoints < 0 ? "-" : "") + whole + "." + (rest < 10 ? "0" : "") + rest + "%";
    }

    private static long digits(String digits) {
        long value = 0;
        for (int i = 0; i < digits.length(); i++) {
            value = Math.addExact(Math.multiplyExact(value, 10L), digits.charAt(i) - '0');
        }
        return value;
    }
}
