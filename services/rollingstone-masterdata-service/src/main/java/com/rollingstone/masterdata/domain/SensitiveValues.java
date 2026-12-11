package com.rollingstone.masterdata.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.masterdata.domain.MasterDataTypes.ChangeKind;
import com.rollingstone.masterdata.domain.MasterDataTypes.IdentifierScheme;
import com.rollingstone.masterdata.domain.MasterDataTypes.Status;

/**
 * The values each kind of sensitive change concerns (ADR-0006 §5), as the JSON a change request keeps before and after:
 * <ul>
 * <li>activation and deactivation: {@code {"status": ...}};</li>
 * <li>identifiers: {@code {"identifiers": [{"scheme", "value"}, ...]}};</li>
 * <li>tracking: {@code {"lotTracked", "serialTracked"}};</li>
 * <li>unit-of-measure conversions: {@code {"uomConversions": [{"uom", "baseUnits"}, ...]}}.</li>
 * </ul>
 * Lists are in a fixed order, so two states compare equal exactly when they hold the same values.
 *
 * <p>Implements: ADR-0006 §5; FEDRAMP §11 "Orders and suppliers".
 */
public final class SensitiveValues {

    private final JsonMapper json;

    public SensitiveValues(JsonMapper json) {
        this.json = json;
    }

    public JsonNode of(ChangeKind kind, Partner partner) {
        return switch (kind) {
            case PARTNER_ACTIVATION, PARTNER_DEACTIVATION -> status(partner.status());
            case PARTNER_IDENTIFIERS -> identifiers(partner.identifiers());
            default -> throw new IllegalArgumentException(kind + " does not concern a partner");
        };
    }

    public JsonNode of(ChangeKind kind, Item item) {
        return switch (kind) {
            case ITEM_TRACKING -> normalized(MasterDataEvents.tracking(item));
            case ITEM_UOM_CONVERSIONS -> normalized(MasterDataEvents.uomConversions(item));
            default -> throw new IllegalArgumentException(kind + " does not concern an item");
        };
    }

    public JsonNode status(Status status) {
        return normalized(Map.of("status", status.name()));
    }

    public JsonNode identifiers(List<Partner.Identifier> identifiers) {
        Partner sorted = new Partner("-", MasterDataTypes.PartnerType.SUPPLIER, "-", Partner.Address.NONE, null,
                identifiers, List.of(), Status.INACTIVE, 0);
        return normalized(Map.of("identifiers", MasterDataEvents.identifiers(sorted)));
    }

    /** The partner with the approved values of {@code after}. */
    public Partner apply(ChangeKind kind, Partner partner, JsonNode after) {
        return switch (kind) {
            case PARTNER_ACTIVATION, PARTNER_DEACTIVATION -> partner.with(Status.valueOf(after.get("status").asString()));
            case PARTNER_IDENTIFIERS -> {
                List<Partner.Identifier> identifiers = new ArrayList<>();
                for (JsonNode identifier : after.get("identifiers")) {
                    identifiers.add(new Partner.Identifier(IdentifierScheme.valueOf(identifier.get("scheme").asString()),
                            identifier.get("value").asString()));
                }
                yield partner.with(identifiers);
            }
            default -> throw new IllegalArgumentException(kind + " does not concern a partner");
        };
    }

    /** The item with the approved values of {@code after}. */
    public Item apply(ChangeKind kind, Item item, JsonNode after) {
        return switch (kind) {
            case ITEM_TRACKING -> item.with(new Item.Tracking(after.get("lotTracked").asBoolean(),
                    after.get("serialTracked").asBoolean()));
            case ITEM_UOM_CONVERSIONS -> {
                List<Item.UomConversion> conversions = new ArrayList<>();
                for (JsonNode conversion : after.get("uomConversions")) {
                    conversions.add(new Item.UomConversion(conversion.get("uom").asString(),
                            conversion.get("baseUnits").asLong()));
                }
                yield item.with(conversions);
            }
            default -> throw new IllegalArgumentException(kind + " does not concern an item");
        };
    }

    /** Written and read back, so numbers have the same node types as a state read from the database. */
    private JsonNode normalized(Object value) {
        return json.readTree(json.writeValueAsString(value));
    }
}
