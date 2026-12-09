package com.rollingstone.test.fixtureapp;

import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.rollingstone.tenant.TenantScopedEntity;

/** Fixture tenant-owned entity. */
@Entity
@Table(name = "widget")
public class Widget extends TenantScopedEntity {

    @Id
    private String id;

    private String name;

    protected Widget() {
    }

    public Widget(String name) {
        this.id = UUID.randomUUID().toString();
        this.name = name;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }
}
