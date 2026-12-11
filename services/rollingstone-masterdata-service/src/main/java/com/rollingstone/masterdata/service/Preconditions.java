package com.rollingstone.masterdata.service;

import com.rollingstone.masterdata.domain.MasterDataProblems;

/**
 * If-Match on every change to an existing record (WMS §19 "Concurrency"): 428 without it, 412 when it is stale.
 *
 * <p>Implements: WMS §19 "Concurrency".
 */
final class Preconditions {

    private Preconditions() {
    }

    static void require(String etag, String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw MasterDataProblems.preconditionRequired();
        }
        if (!etag.equals(ifMatch.trim())) {
            throw MasterDataProblems.preconditionFailed();
        }
    }
}
