package com.rollingstone.facility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.rollingstone.facility.domain.Location;
import com.rollingstone.facility.domain.LocationGenerator;
import com.rollingstone.facility.domain.LocationGenerator.Axis;
import com.rollingstone.facility.domain.LocationGenerator.PickSequence;
import com.rollingstone.facility.domain.LocationGenerator.Request;

/**
 * The bulk generation expansion: codes from the pattern, padding, value lists, serpentine pick sequence, and the
 * refusals that keep codes unique and well-formed (Phase 3a §3.3; AC9).
 */
class LocationGeneratorTest {

    static final Location.Attributes DEFAULTS = new Location.Attributes(null, null, null, null, null, null, null, null,
            null);

    static Request request(String pattern, Axis aisles, Axis bays, Axis levels, PickSequence sequence) {
        return new Request("WH1", "PICK", pattern, aisles, bays, levels, sequence, DEFAULTS);
    }

    static Axis range(int from, int to, int width) {
        return new Axis(from, to, width, null);
    }

    static Axis values(String... values) {
        return new Axis(null, null, null, List.of(values));
    }

    @Test
    void codesFollowThePatternInAisleBayLevelOrder() {
        List<Location> locations = LocationGenerator.generate(request("{zone}-{aisle}-{bay}-{level}", range(1, 2, 2),
                range(9, 10, 3), values("A", "B"), null));
        assertThat(locations).extracting(Location::code).containsExactly("PICK-01-009-A", "PICK-01-009-B",
                "PICK-01-010-A", "PICK-01-010-B", "PICK-02-009-A", "PICK-02-009-B", "PICK-02-010-A", "PICK-02-010-B");
        assertThat(locations.getFirst().aisle()).isEqualTo("01");
        assertThat(locations.getFirst().bay()).isEqualTo("009");
        assertThat(locations.getFirst().level()).isEqualTo("A");
        assertThat(locations).allSatisfy(l -> assertThat(l.attributes().pickSequence()).isNull());
    }

    @Test
    void aSerpentinePickSequenceWalksEveryOtherAisleBackwards() {
        List<Location> locations = LocationGenerator.generate(request("{aisle}{bay}{level}", range(1, 2, 0),
                range(1, 3, 0), values("A"), new PickSequence(100, 5, true)));
        assertThat(locations).extracting(Location::code).containsExactly("11A", "12A", "13A", "23A", "22A", "21A");
        assertThat(locations).extracting(l -> l.attributes().pickSequence()).containsExactly(100L, 105L, 110L, 115L,
                120L, 125L);
    }

    @Test
    void invalidRequestsAreRefusedWholesale() {
        assertThatThrownBy(() -> LocationGenerator.generate(request("{aisle}-{bay}", range(1, 1, 0), range(1, 1, 0),
                range(1, 1, 0), null))).hasMessageContaining("{level}");
        assertThatThrownBy(() -> LocationGenerator.generate(request("{aisle}{bay}{level}", range(1, 11, 0),
                range(1, 11, 0), range(1, 1, 0), null))).as("1-11-1 and 11-1-1 collide").hasMessageContaining("more than once");
        assertThatThrownBy(() -> LocationGenerator.generate(request("{aisle} {bay} {level}", range(1, 1, 0),
                range(1, 1, 0), range(1, 1, 0), null))).hasMessageContaining("is not 1-64");
        assertThatThrownBy(() -> LocationGenerator.generate(request("{aisle}{bay}{level}", range(1, 200, 0),
                range(1, 200, 0), range(1, 1, 0), null))).hasMessageContaining("At most 20000");
        assertThatThrownBy(() -> LocationGenerator.generate(request("{aisle}{bay}{level}", range(3, 1, 0),
                range(1, 1, 0), range(1, 1, 0), null))).hasMessageContaining("from <= to");
        assertThatThrownBy(() -> LocationGenerator.generate(request("{aisle}{bay}{level}", values("A", "A"),
                range(1, 1, 0), range(1, 1, 0), null))).hasMessageContaining("repeat");
        assertThatThrownBy(() -> LocationGenerator.generate(request("{aisle}{bay}{level}", new Axis(1, 2, 0,
                List.of("A")), range(1, 1, 0), range(1, 1, 0), null))).hasMessageContaining("not both");
        assertThatThrownBy(() -> LocationGenerator.generate(request("{aisle}{bay}{level}", range(1, 1, 0),
                range(1, 1, 0), range(1, 1, 0), new PickSequence(0, 0, false)))).hasMessageContaining("positive");
    }
}
