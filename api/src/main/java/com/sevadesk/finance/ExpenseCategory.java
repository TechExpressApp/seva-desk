package com.sevadesk.finance;

/** The category of an expense, chosen alongside its purpose. */
public enum ExpenseCategory {
    UTILITIES("Utilities"),
    PRASADAM("Prasadam"),
    FESTIVALS("Festivals"),
    FLOWERS("Flowers"),
    GUEST_EXPENSES("Guest Expenses"),
    TEMPLE_CONSTRUCTION("Temple Construction"),
    MISC("Misc");

    private final String label;

    ExpenseCategory(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
