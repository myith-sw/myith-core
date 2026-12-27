package com.myith.core.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface JobProfileJpaRepository extends JpaRepository<JobProfileJpaEntity, JobProfileJpaEntity.JobProfileId> {

    interface JobAxes {
        String getJobCode();
        String getAxes();
    }

    @Query("""
            SELECT jp.jobCode AS jobCode, jp.axes AS axes FROM JobProfileJpaEntity jp
            WHERE jp.jobCode IN :codes AND jp.version = (
                SELECT MAX(p.version) FROM JobProfileJpaEntity p WHERE p.jobCode = jp.jobCode
            )
            """)
    List<JobAxes> findLatestAxes(List<String> codes);

    @Query("SELECT jp FROM JobProfileJpaEntity jp WHERE jp.jobCode = :jobCode ORDER BY jp.version DESC LIMIT 1")
    Optional<JobProfileJpaEntity> findLatestByJobCode(String jobCode);
}
