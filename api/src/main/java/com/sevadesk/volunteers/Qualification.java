package com.sevadesk.volunteers;

import com.sevadesk.contacts.DevoteeStatus;

/** Who may do a service. Second initiated devotees are first initiated too, so they may also do Arati services. */
public enum Qualification {
    BRAHMANA("Brahmana service", "Second initiated devotees"),
    ARATI("Arati service", "First or second initiated devotees"),
    TEMPLE("Temple service", "Any devotee");

    private final String label;
    private final String who;

    Qualification(String label, String who) {
        this.label = label;
        this.who = who;
    }

    public String label() { return label; }
    public String who() { return who; }

    public boolean allows(DevoteeStatus status) {
        return switch (this) {
            case BRAHMANA -> status == DevoteeStatus.SECOND_INITIATED;
            case ARATI -> status == DevoteeStatus.FIRST_INITIATED || status == DevoteeStatus.SECOND_INITIATED;
            case TEMPLE -> true;
        };
    }
}
