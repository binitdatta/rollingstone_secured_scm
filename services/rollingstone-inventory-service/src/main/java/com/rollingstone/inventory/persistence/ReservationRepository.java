package com.rollingstone.inventory.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import com.rollingstone.inventory.domain.Reservation;

/**
 * Reservations under the Hibernate tenant filter (DEV-02 control 1).
 *
 * <p>Implements: WMS §06 "Reservation"; DEV-02.
 */
public interface ReservationRepository extends JpaRepository<Reservation, String> {
}
