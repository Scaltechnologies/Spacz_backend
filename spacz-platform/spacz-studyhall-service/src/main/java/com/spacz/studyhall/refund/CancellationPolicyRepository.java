package com.spacz.studyhall.refund;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Optional;

public interface CancellationPolicyRepository extends JpaRepository<CancellationPolicy, Long> {

    Optional<CancellationPolicy> findFirstByEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(Instant at);
}
