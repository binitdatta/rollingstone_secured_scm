package com.rollingstone.masterdata.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.rollingstone.masterdata.domain.MasterDataTypes.IdentifierScheme;
import com.rollingstone.masterdata.domain.MasterDataTypes.PartnerType;
import com.rollingstone.masterdata.domain.MasterDataTypes.Status;
import com.rollingstone.masterdata.domain.Partner;
import com.rollingstone.policy.ScopeFilter;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * Business partners with their identifiers and service calendar, with optimistic concurrency on the version. Every
 * statement names the tenant (DEV-02 control 3); lists also carry the caller's owner scope (ADR-0006 §4): an
 * owner-limited caller sees no other inventory owner.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4; WMS §04 "Business partners"; WMS §19; DEV-02.
 */
@Component
@TenantScopedSqlAccess(justification = "Master-data persistence: JDBC with an explicit tenant on every statement")
public class PartnerStore {

    private static final String COLUMNS = "partner_id, partner_type, name, address_line1, address_line2, city, region,"
            + " postal_code, country, time_zone, status, version";

    private final JdbcClient jdbc;

    public PartnerStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    public Optional<Partner> find(TenantKey tenant, String partnerId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM business_partner WHERE tenant_id = :tenant AND partner_id = :partner")
                .param("tenant", tenant.value())
                .param("partner", partnerId)
                .query((row, n) -> partner(row, identifiers(tenant, partnerId), windows(tenant, partnerId)))
                .optional();
    }

    /** A page of partners in the caller's scope, by ID, without identifiers and calendar. */
    public List<Partner> list(TenantKey tenant, PartnerType type, Status status, String after, int limit,
            ScopeFilter scope) {
        if (scope.isNone()) {
            // Deny by default (ADR-0006 §4): without a scope there is nothing to list, not even shared partners.
            return List.of();
        }
        ScopeFilter.Predicate owners = scope.ownerPredicate("partner_id");
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM business_partner WHERE tenant_id = :tenant"
                + " AND (partner_type <> 'INVENTORY_OWNER' OR " + owners.sql() + ")");
        if (type != null) {
            sql.append(" AND partner_type = :type");
        }
        if (status != null) {
            sql.append(" AND status = :status");
        }
        if (after != null) {
            sql.append(" AND partner_id > :after");
        }
        sql.append(" ORDER BY partner_id LIMIT :limit");
        JdbcClient.StatementSpec statement = jdbc.sql(sql.toString())
                .param("tenant", tenant.value())
                .params(owners.params())
                .param("limit", limit);
        if (type != null) {
            statement = statement.param("type", type.name());
        }
        if (status != null) {
            statement = statement.param("status", status.name());
        }
        if (after != null) {
            statement = statement.param("after", after);
        }
        return statement.query((row, n) -> partner(row, List.of(), List.of())).list();
    }

    /**
     * Inserts the partner at version 1 with its identifiers and calendar.
     *
     * @return false if a partner with this ID exists
     * @throws DuplicateKeyException if an identifier names another partner already
     */
    public boolean insert(TenantKey tenant, Partner partner, String by, Instant now) {
        try {
            jdbc.sql("INSERT INTO business_partner (tenant_id, partner_id, partner_type, name, address_line1,"
                    + " address_line2, city, region, postal_code, country, time_zone, status, version, created_at,"
                    + " updated_at, updated_by) VALUES (:tenant, :partner, :type, :name, :line1, :line2, :city, :region,"
                    + " :postal, :country, :zone, :status, 1, :now, :now, :by)")
                    .param("tenant", tenant.value())
                    .param("partner", partner.partnerId())
                    .param("type", partner.type().name())
                    .param("name", partner.name())
                    .param("line1", partner.address().line1())
                    .param("line2", partner.address().line2())
                    .param("city", partner.address().city())
                    .param("region", partner.address().region())
                    .param("postal", partner.address().postalCode())
                    .param("country", partner.address().country())
                    .param("zone", partner.timeZone())
                    .param("status", partner.status().name())
                    .param("now", Timestamp.from(now))
                    .param("by", by)
                    .update();
        }
        catch (DuplicateKeyException ex) {
            return false;
        }
        writeChildren(tenant, partner);
        return true;
    }

    /**
     * Writes every field, identifiers and calendar included, and moves to the next version if the partner is still at
     * {@code expectedVersion}.
     *
     * @return false if the version had moved on (412)
     * @throws DuplicateKeyException if an identifier names another partner already
     */
    public boolean update(TenantKey tenant, Partner partner, long expectedVersion, String by, Instant now) {
        int updated = jdbc.sql("UPDATE business_partner SET name = :name, address_line1 = :line1, address_line2 = :line2,"
                + " city = :city, region = :region, postal_code = :postal, country = :country, time_zone = :zone,"
                + " status = :status, version = version + 1, updated_at = :now, updated_by = :by"
                + " WHERE tenant_id = :tenant AND partner_id = :partner AND version = :expected")
                .param("name", partner.name())
                .param("line1", partner.address().line1())
                .param("line2", partner.address().line2())
                .param("city", partner.address().city())
                .param("region", partner.address().region())
                .param("postal", partner.address().postalCode())
                .param("country", partner.address().country())
                .param("zone", partner.timeZone())
                .param("status", partner.status().name())
                .param("now", Timestamp.from(now))
                .param("by", by)
                .param("tenant", tenant.value())
                .param("partner", partner.partnerId())
                .param("expected", expectedVersion)
                .update();
        if (updated != 1) {
            return false;
        }
        jdbc.sql("DELETE FROM partner_identifier WHERE tenant_id = :tenant AND partner_id = :partner")
                .param("tenant", tenant.value())
                .param("partner", partner.partnerId())
                .update();
        jdbc.sql("DELETE FROM partner_service_window WHERE tenant_id = :tenant AND partner_id = :partner")
                .param("tenant", tenant.value())
                .param("partner", partner.partnerId())
                .update();
        writeChildren(tenant, partner);
        return true;
    }

    /** The partner an identifier belongs to, if any. */
    public Optional<String> identifiedBy(TenantKey tenant, IdentifierScheme scheme, String value) {
        return jdbc.sql("SELECT partner_id FROM partner_identifier WHERE tenant_id = :tenant AND scheme = :scheme"
                + " AND value = :value")
                .param("tenant", tenant.value())
                .param("scheme", scheme.name())
                .param("value", value)
                .query(String.class)
                .optional();
    }

    private void writeChildren(TenantKey tenant, Partner partner) {
        for (Partner.Identifier identifier : partner.identifiers()) {
            jdbc.sql("INSERT INTO partner_identifier (tenant_id, partner_id, scheme, value)"
                    + " VALUES (:tenant, :partner, :scheme, :value)")
                    .param("tenant", tenant.value())
                    .param("partner", partner.partnerId())
                    .param("scheme", identifier.scheme().name())
                    .param("value", identifier.value())
                    .update();
        }
        for (Partner.ServiceWindow window : partner.serviceCalendar()) {
            jdbc.sql("INSERT INTO partner_service_window (tenant_id, partner_id, day_of_week, opens, closes)"
                    + " VALUES (:tenant, :partner, :day, :opens, :closes)")
                    .param("tenant", tenant.value())
                    .param("partner", partner.partnerId())
                    .param("day", window.day().name())
                    .param("opens", window.opens())
                    .param("closes", window.closes())
                    .update();
        }
    }

    private List<Partner.Identifier> identifiers(TenantKey tenant, String partnerId) {
        return jdbc.sql("SELECT scheme, value FROM partner_identifier WHERE tenant_id = :tenant AND partner_id = :partner")
                .param("tenant", tenant.value())
                .param("partner", partnerId)
                .query((row, n) -> new Partner.Identifier(IdentifierScheme.valueOf(row.getString("scheme")),
                        row.getString("value")))
                .list();
    }

    private List<Partner.ServiceWindow> windows(TenantKey tenant, String partnerId) {
        return jdbc.sql("SELECT day_of_week, opens, closes FROM partner_service_window"
                + " WHERE tenant_id = :tenant AND partner_id = :partner")
                .param("tenant", tenant.value())
                .param("partner", partnerId)
                .query((row, n) -> new Partner.ServiceWindow(DayOfWeek.valueOf(row.getString("day_of_week")),
                        row.getObject("opens", LocalTime.class), row.getObject("closes", LocalTime.class)))
                .list();
    }

    private static Partner partner(ResultSet row, List<Partner.Identifier> identifiers,
            List<Partner.ServiceWindow> windows) throws SQLException {
        return new Partner(row.getString("partner_id"), PartnerType.valueOf(row.getString("partner_type")),
                row.getString("name"), new Partner.Address(row.getString("address_line1"), row.getString("address_line2"),
                        row.getString("city"), row.getString("region"), row.getString("postal_code"),
                        row.getString("country")),
                row.getString("time_zone"), identifiers, windows, Status.valueOf(row.getString("status")),
                row.getLong("version"));
    }
}
