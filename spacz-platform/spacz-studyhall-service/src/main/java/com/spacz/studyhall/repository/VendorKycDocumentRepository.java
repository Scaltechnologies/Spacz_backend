package com.spacz.studyhall.repository;

import com.spacz.studyhall.entity.KycDocumentType;
import com.spacz.studyhall.entity.VendorKycDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface VendorKycDocumentRepository extends JpaRepository<VendorKycDocument, Long> {

    List<VendorKycDocument> findByVendorIdOrderByDocumentTypeAsc(Long vendorId);

    Optional<VendorKycDocument> findByVendorIdAndDocumentType(Long vendorId, KycDocumentType type);

    Optional<VendorKycDocument> findByIdAndVendorId(Long id, Long vendorId);
}
