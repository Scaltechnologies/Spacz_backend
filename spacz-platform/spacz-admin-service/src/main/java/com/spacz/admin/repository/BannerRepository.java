package com.spacz.admin.repository;

import com.spacz.admin.entity.Banner;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface BannerRepository extends JpaRepository<Banner, Long> {

    List<Banner> findAllByOrderByDisplayOrderAscCreatedAtDesc();

    List<Banner> findByStatusOrderByDisplayOrderAscCreatedAtDesc(Banner.Status status);

    List<Banner> findBySubmittedByVendorIdOrderByCreatedAtDesc(Long vendorId);

    @Query("""
            select b from Banner b
            where b.active = true and b.status = com.spacz.admin.entity.Banner.Status.APPROVED
              and b.startAt <= :now and b.endAt > :now
            order by b.displayOrder asc, b.createdAt desc""")
    List<Banner> findLive(@Param("now") Instant now);
}
