package com.rollingstone.masterdata.domain;

/**
 * The GS1 mod-10 check digit of GTINs and GLNs (GS1 General Specifications §7.9). Arithmetic, not cryptography.
 *
 * <p>Implements: WMS §04 "Product master" (GTIN/barcodes), "Business partners" (identifiers).
 */
public final class Gs1 {

    private Gs1() {
    }

    /** Whether the last digit of {@code digits} is the GS1 check digit of the others. */
    public static boolean validCheckDigit(String digits) {
        if (digits == null || digits.length() < 2 || !digits.chars().allMatch(Character::isDigit)) {
            return false;
        }
        return checkDigit(digits.substring(0, digits.length() - 1)) == digits.charAt(digits.length() - 1) - '0';
    }

    /** The check digit for {@code body}: from the right, weights 3, 1, 3, 1, ... */
    public static int checkDigit(String body) {
        int sum = 0;
        for (int i = 0; i < body.length(); i++) {
            int digit = body.charAt(body.length() - 1 - i) - '0';
            sum += i % 2 == 0 ? digit * 3 : digit;
        }
        return (10 - sum % 10) % 10;
    }
}
