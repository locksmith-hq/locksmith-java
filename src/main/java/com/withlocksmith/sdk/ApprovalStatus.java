package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonProperty;

/** What came of a call that a person must approve first. */
public enum ApprovalStatus {
    /** Nobody decided yet. */
    @JsonProperty("waiting")
    WAITING,
    /** Make the same call again. */
    @JsonProperty("approved")
    APPROVED,
    /** A person refused. */
    @JsonProperty("denied")
    DENIED,
    /** Nobody decided in time, or the approval was already used. */
    @JsonProperty("expired")
    EXPIRED
}
