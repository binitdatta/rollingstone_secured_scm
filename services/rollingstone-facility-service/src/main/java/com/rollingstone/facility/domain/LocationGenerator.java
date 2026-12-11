package com.rollingstone.facility.domain;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import com.rollingstone.facility.domain.FacilityTypes.LocationStatus;
import com.rollingstone.facility.domain.Location.Attributes;

/**
 * Expands a bulk generation request into locations: aisles × bays × levels, each code built from a pattern, with an
 * optional pick sequence (WMS §04 "Location attributes": pick sequence). Pure: it touches no database, so the whole
 * expansion is validated before anything is written.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.3 "bulk location generation", §6 AC9.
 */
public final class LocationGenerator {

    /** The most locations one request may generate. */
    public static final int MAX_LOCATIONS = 20_000;

    public static final Pattern CODE = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    private static final Pattern VALUE = Pattern.compile("[A-Za-z0-9]{1,16}");

    /** Numbers {@code from..to}, zero-padded to {@code width}; or the given {@code values}, in order. */
    public record Axis(Integer from, Integer to, Integer width, List<String> values) {

        List<String> expand(String name) {
            if (values != null && !values.isEmpty()) {
                if (from != null || to != null) {
                    throw new IllegalArgumentException(name + ": give either values or from/to, not both");
                }
                values.forEach(value -> {
                    if (value == null || !VALUE.matcher(value).matches()) {
                        throw new IllegalArgumentException(name + ": values are 1-16 letters or digits");
                    }
                });
                if (new HashSet<>(values).size() != values.size()) {
                    throw new IllegalArgumentException(name + ": values repeat");
                }
                return List.copyOf(values);
            }
            if (from == null || to == null || from < 0 || to < from) {
                throw new IllegalArgumentException(name + ": from and to are needed, with 0 <= from <= to");
            }
            int pad = width == null ? 0 : width;
            if (pad < 0 || pad > 8) {
                throw new IllegalArgumentException(name + ": width is 0-8");
            }
            if ((long) to - from + 1 > MAX_LOCATIONS) {
                throw new IllegalArgumentException(name + ": at most " + MAX_LOCATIONS + " values");
            }
            List<String> expanded = new ArrayList<>();
            for (int value = from; value <= to; value++) {
                expanded.add(pad == 0 ? Integer.toString(value) : String.format("%0" + pad + "d", value));
            }
            return expanded;
        }
    }

    /**
     * Pick sequence {@code start, start + step, ...} in aisle, bay, level order; with {@code serpentine}, every second
     * aisle is walked in reverse bay order, so a picker walks up one aisle and down the next.
     */
    public record PickSequence(long start, long step, boolean serpentine) {
    }

    public record Request(String warehouseId, String zoneCode, String codePattern, Axis aisles, Axis bays, Axis levels,
            PickSequence pickSequence, Attributes attributes) {
    }

    private LocationGenerator() {
    }

    /**
     * @throws IllegalArgumentException with a message for the caller, if the request is invalid
     */
    public static List<Location> generate(Request request) {
        String pattern = request.codePattern();
        if (pattern == null || !pattern.contains("{aisle}") || !pattern.contains("{bay}") || !pattern.contains("{level}")) {
            throw new IllegalArgumentException("codePattern must contain {aisle}, {bay} and {level}; {zone} is optional");
        }
        List<String> aisles = request.aisles().expand("aisles");
        List<String> bays = request.bays().expand("bays");
        List<String> levels = request.levels().expand("levels");
        long count = (long) aisles.size() * bays.size() * levels.size();
        if (count > MAX_LOCATIONS) {
            throw new IllegalArgumentException("At most " + MAX_LOCATIONS + " locations per request; this asks for " + count);
        }
        PickSequence sequence = request.pickSequence();
        if (sequence != null && sequence.step() <= 0) {
            throw new IllegalArgumentException("pickSequence.step must be positive");
        }
        List<Location> locations = new ArrayList<>((int) count);
        Set<String> codes = new HashSet<>();
        long next = sequence == null ? 0 : sequence.start();
        for (int a = 0; a < aisles.size(); a++) {
            List<String> walk = sequence != null && sequence.serpentine() && a % 2 == 1 ? reversed(bays) : bays;
            for (String bay : walk) {
                for (String level : levels) {
                    String code = pattern.replace("{zone}", request.zoneCode()).replace("{aisle}", aisles.get(a))
                            .replace("{bay}", bay).replace("{level}", level);
                    if (!CODE.matcher(code).matches()) {
                        throw new IllegalArgumentException("Generated code " + code
                                + " is not 1-64 letters, digits, '.', '_', ':' or '-'");
                    }
                    if (!codes.add(code)) {
                        throw new IllegalArgumentException("The pattern generates code " + code + " more than once");
                    }
                    Attributes attributes = sequence == null ? request.attributes()
                            : request.attributes().withPickSequence(next);
                    next += sequence == null ? 0 : sequence.step();
                    locations.add(new Location(request.warehouseId(), code, request.zoneCode(), aisles.get(a), bay,
                            level, attributes, LocationStatus.ACTIVE, null, 1));
                }
            }
        }
        return locations;
    }

    private static List<String> reversed(List<String> values) {
        List<String> copy = new ArrayList<>(values);
        java.util.Collections.reverse(copy);
        return copy;
    }
}
