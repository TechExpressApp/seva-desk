package com.sevadesk.finance;

/** The category of an expense, chosen alongside its purpose. Listed in the order the screens show them. */
public enum ExpenseCategory {
    MISC("Misc"),
    FESTIVALS("Festivals"),
    FLOWERS("Flowers"),
    GUEST_EXPENSES("Guest Expenses"),
    MAINTENANCE_REPAIRS("Maintenance & Repairs"),
    DONATIONS("Donations"),
    RENT("Rent"),
    TEMPLE_CONSTRUCTION("Temple Construction"),
    PRASADAM("Prasadam"),
    SUPPLIES("Supplies"),
    TAXES_FEES("Taxes & Fees"),
    UTILITIES("Utilities");

    private final String label;

    ExpenseCategory(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
