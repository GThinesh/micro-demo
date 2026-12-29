package com.microdemo.members.domain;

public enum MemberStatus {
    ACTIVE,
    SUSPENDED,
    DELINQUENT;

    public boolean canTransitionTo(MemberStatus target) {
        if (target == null || target == this) {
            return false;
        }
        return switch (this) {
            case ACTIVE -> target == SUSPENDED || target == DELINQUENT;
            case SUSPENDED -> target == ACTIVE;
            case DELINQUENT -> target == ACTIVE || target == SUSPENDED;
        };
    }
}
