package com.rollingstone.test.fixtureapp;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/** Fixture repository with a derived query and a JPQL query. */
public interface WidgetRepository extends JpaRepository<Widget, String> {

    List<Widget> findByName(String name);

    @Query("select w from Widget w where w.name like :prefix%")
    List<Widget> findByPrefix(String prefix);
}
