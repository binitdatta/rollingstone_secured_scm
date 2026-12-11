package com.rollingstone.masterdata.domain;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Comparator;
import java.util.List;

import com.rollingstone.masterdata.domain.MasterDataTypes.IdentifierScheme;
import com.rollingstone.masterdata.domain.MasterDataTypes.PartnerType;
import com.rollingstone.masterdata.domain.MasterDataTypes.Status;

/**
 * A business partner (WMS §04): supplier, store, inventory owner, carrier or customer destination, with its
 * identifiers, address and service calendar. Its version is the ETag (WMS §19) and the aggregate version of
 * {@code PartnerChanged}.
 *
 * <p>Implements: WMS §04 "Business partners"; WMS §19 "Concurrency"; ADR-0006 §5.
 */
public record Partner(String partnerId, PartnerType type, String name, Address address, String timeZone,
        List<Identifier> identifiers, List<ServiceWindow> serviceCalendar, Status status, long version) {

    public Partner {
        identifiers = identifiers.stream().sorted(Comparator.comparing(Identifier::scheme)
                .thenComparing(Identifier::value)).toList();
        serviceCalendar = serviceCalendar.stream().sorted(Comparator.comparing(ServiceWindow::day)
                .thenComparing(ServiceWindow::opens)).toList();
    }

    public record Address(String line1, String line2, String city, String region, String postalCode, String country) {

        public static final Address NONE = new Address(null, null, null, null, null, null);
    }

    public record Identifier(IdentifierScheme scheme, String value) {
    }

    /** A weekly window in the partner's time zone, e.g. receiving hours. */
    public record ServiceWindow(DayOfWeek day, LocalTime opens, LocalTime closes) {
    }

    public String etag() {
        return "\"v" + version + "\"";
    }

    /** The owner this partner is, for owner scopes (ADR-0006 §2): itself if an inventory owner, otherwise none. */
    public String scopeOwner() {
        return type == PartnerType.INVENTORY_OWNER ? partnerId : null;
    }

    public Partner with(Status newStatus) {
        return new Partner(partnerId, type, name, address, timeZone, identifiers, serviceCalendar, newStatus, version);
    }

    public Partner with(List<Identifier> newIdentifiers) {
        return new Partner(partnerId, type, name, address, timeZone, newIdentifiers, serviceCalendar, status, version);
    }
}
