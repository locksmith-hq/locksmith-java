package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * The agent's grants that have not expired.
 *
 * @param agentId the agent's id
 * @param grants the grants
 */
public record GrantList(
        @JsonProperty("agent_id") String agentId, @JsonProperty("grants") List<Grant> grants) {}
