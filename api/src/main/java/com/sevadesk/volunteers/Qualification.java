package com.sevadesk.volunteers;

import com.sevadesk.contacts.DevoteeStatus;

/**
 * Who may do a service. Second initiated devotees are first initiated too, so they may also do First Initiation
 * services. Core Devotee services are for contacts marked as core devotees; Anyone services are open to every
 * devotee, and only those can be joined by devotees themselves in the app.
 */
public enum Qualification {
    SECOND_INITIATION("Second Initiation", "Second initiated devotees"),
    FIRST_INITIATION("First Initiation", "First or second initiated devotees"),
    CORE_DEVOTEE("Core Devotee", "Core devotees"),
    ANYONE("Anyone", "Any devotee");

    private final String label;
    private final String who;

    Qualification(String label, String who) {
        this.label = label;
        this.who = who;
    }

    public String label() { return label; }
    public String who() { return who; }

    public boolean allows(DevoteeStatus status, boolean coreDevotee) {
        return switch (this) {
            case SECOND_INITIATION -> status == DevoteeStatus.SECOND_INITIATED;
            case FIRST_INITIATION -> status == DevoteeStatus.FIRST_INITIATED || status == DevoteeStatus.SECOND_INITIATED;
            case CORE_DEVOTEE -> coreDevotee;
            case ANYONE -> true;
        };
    }

    /** The SQL condition on contact c for the devotees who qualify */
    String where() {
        return switch (this) {
            case SECOND_INITIATION -> "c.devotee_status = 'SECOND_INITIATED'";
            case FIRST_INITIATION -> "c.devotee_status in ('FIRST_INITIATED', 'SECOND_INITIATED')";
            case CORE_DEVOTEE -> "c.core_devotee";
            case ANYONE -> "true";
        };
    }
}
