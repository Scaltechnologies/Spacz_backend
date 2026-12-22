package com.spacz.admin.firebase.repository;

import com.spacz.admin.firebase.entity.FirebaseConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface FirebaseConfigRepository extends JpaRepository<FirebaseConfig, Long> {

    /** The platform's only row, if an admin has saved one. */
    Optional<FirebaseConfig> findBySingletonTrue();
}
