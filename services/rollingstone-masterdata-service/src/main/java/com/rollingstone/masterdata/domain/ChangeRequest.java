package com.rollingstone.masterdata.domain;

import java.time.Instant;

import tools.jackson.databind.JsonNode;

import com.rollingstone.masterdata.domain.MasterDataTypes.ChangeKind;
import com.rollingstone.masterdata.domain.MasterDataTypes.ChangeStatus;
import com.rollingstone.masterdata.domain.MasterDataTypes.TargetType;
import com.rollingstone.security.token.ActorType;

/**
 * The dual-approval record of one sensitive master-data change (ADR-0006 §5; FEDRAMP §11 "Orders and suppliers"): the
 * maker, the values before and after, and the checker's decision with its reason. The change takes effect only when a
 * different person with the approver role approves it.
 *
 * @param targetId the partner ID, or {@code <owner>/<sku>} for an item
 * @param ownerId the inventory owner whose scope the request falls in (ADR-0006 §2), or {@code null}
 * @param before the sensitive values when the change was proposed; approval applies {@code after} only while the record
 *        still has them
 *
 * <p>Implements: ADR-0006 §5; WMS §15 "Separation of duties"; FEDRAMP §11, §18 "Execution".
 */
public record ChangeRequest(String requestId, ChangeKind kind, TargetType targetType, String targetId, String ownerId,
        JsonNode before, JsonNode after, String makerReason, ChangeStatus status, String makerSubject,
        ActorType makerActorType, Instant madeAt, String checkerSubject, ActorType checkerActorType, Instant decidedAt,
        String decisionReason, long version) {

    public String etag() {
        return "\"v" + version + "\"";
    }
}
