package com.rollingstone.test.arch.fixtures.bad;

import jakarta.persistence.EntityManager;

/** Fixture: violates UNSCOPED_SQL_ONLY_IN_TENANT_SCOPED_SQL_ACCESS (native SQL through JPA). */
public class BadNativeQuery {

    public Object all(EntityManager entityManager) {
        return entityManager.createNativeQuery("select * from reservation").getResultList();
    }
}
