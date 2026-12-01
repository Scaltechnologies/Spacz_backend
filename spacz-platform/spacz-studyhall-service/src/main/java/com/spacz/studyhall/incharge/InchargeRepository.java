package com.spacz.studyhall.incharge;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface InchargeRepository extends JpaRepository<Incharge, Long> {

    @EntityGraph(attributePaths = "assignments")
    Optional<Incharge> findByAccountId(Long accountId);

    @EntityGraph(attributePaths = "assignments")
    List<Incharge> findByVendorIdOrderByCreatedAtDesc(Long vendorId);

    @EntityGraph(attributePaths = "assignments")
    Optional<Incharge> findByIdAndVendorId(Long id, Long vendorId);
}
