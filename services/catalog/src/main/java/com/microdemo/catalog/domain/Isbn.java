package com.microdemo.catalog.domain;

public record Isbn(String value) {

    public static Isbn of(String raw) {
        String normalized = raw.replace("-", "").replace(" ", "").toUpperCase();
        boolean valid = switch (normalized.length()) {
            case 10 -> validIsbn10(normalized);
            case 13 -> validIsbn13(normalized);
            default -> false;
        };
        if (!valid) {
            throw new IllegalArgumentException("Invalid ISBN: " + raw);
        }
        return new Isbn(normalized);
    }

    private static boolean validIsbn13(String isbn) {
        int sum = 0;
        for (int i = 0; i < 12; i++) {
            char c = isbn.charAt(i);
            if (!Character.isDigit(c)) {
                return false;
            }
            sum += (c - '0') * (i % 2 == 0 ? 1 : 3);
        }
        char check = isbn.charAt(12);
        if (!Character.isDigit(check)) {
            return false;
        }
        return (10 - (sum % 10)) % 10 == check - '0';
    }

    private static boolean validIsbn10(String isbn) {
        int sum = 0;
        for (int i = 0; i < 9; i++) {
            char c = isbn.charAt(i);
            if (!Character.isDigit(c)) {
                return false;
            }
            sum += (c - '0') * (10 - i);
        }
        char check = isbn.charAt(9);
        int checkValue = check == 'X' ? 10 : Character.isDigit(check) ? check - '0' : -1;
        if (checkValue < 0) {
            return false;
        }
        return (sum + checkValue) % 11 == 0;
    }

    @Override
    public String toString() {
        return value;
    }
}
