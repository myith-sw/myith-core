package com.myith.core.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface NcsUnitJpaRepository extends JpaRepository<NcsUnitJpaEntity, String> {
    interface UnitName {
        String getCode();
        String getName();
    }

    List<UnitName> findByCodeIn(List<String> codes);
}
