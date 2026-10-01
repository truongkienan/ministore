package com.ministore.catalog.repository;

import com.ministore.catalog.domain.Unit;
import org.springframework.data.jpa.repository.JpaRepository;

/** String key, not UUID — units use their natural code. */
public interface UnitRepository extends JpaRepository<Unit, String> {
}
