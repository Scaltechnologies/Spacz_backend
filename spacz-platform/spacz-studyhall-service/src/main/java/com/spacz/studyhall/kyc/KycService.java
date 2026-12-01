package com.spacz.studyhall.kyc;

import com.spacz.studyhall.storage.HallImageStorageProperties;
import com.spacz.studyhall.entity.KycDocumentType;
import com.spacz.studyhall.entity.KycStatus;
import com.spacz.studyhall.entity.VendorKycDocument;
import com.spacz.studyhall.entity.VendorProfile;
import com.spacz.studyhall.exception.BusinessRuleException;
import com.spacz.studyhall.exception.ResourceNotFoundException;
import com.spacz.studyhall.repository.VendorKycDocumentRepository;
import com.spacz.studyhall.repository.VendorProfileRepository;
import com.spacz.studyhall.storage.HallImageStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Vendor KYC: the vendor uploads identity / business documents and submits them; an admin verifies or rejects
 * them (with a reason). Files are kept in the private part of the storage (keys under {@code kyc/}), which the
 * public media endpoint never serves.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KycService {

    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] PDF = {'%', 'P', 'D', 'F'};

    private final VendorProfileRepository vendorRepository;
    private final VendorKycDocumentRepository documentRepository;
    private final HallImageStorage storage;
    private final HallImageStorageProperties storageProperties;
    private final Clock clock;

    public record DocumentView(Long id, KycDocumentType documentType, String documentNumber, String contentType,
                               long sizeBytes, String originalFilename, Instant uploadedAt) {
        static DocumentView of(VendorKycDocument d) {
            return new DocumentView(d.getId(), d.getDocumentType(), d.getDocumentNumber(), d.getContentType(),
                    d.getSizeBytes(), d.getOriginalFilename(), d.getUploadedAt());
        }
    }

    public record KycView(Long vendorId, KycStatus status, String rejectionReason, Instant submittedAt,
                          Instant reviewedAt, List<DocumentView> documents) {
    }

    public record StoredFile(String contentType, long sizeBytes, String filename, InputStream content) {
    }

    @Transactional(readOnly = true)
    public KycView get(Long vendorId) {
        VendorProfile vendor = vendor(vendorId);
        return view(vendor);
    }

    @Transactional
    public KycView upload(Long vendorId, KycDocumentType type, String documentNumber, MultipartFile file) {
        VendorProfile vendor = vendor(vendorId);
        if (vendor.getKycStatus() == KycStatus.VERIFIED) {
            throw new BusinessRuleException("KYC_ALREADY_VERIFIED", "Your KYC is already verified. Contact support to change it.");
        }
        if (file == null || file.isEmpty()) {
            throw new BusinessRuleException("EMPTY_FILE", "Choose a file to upload");
        }
        if (file.getSize() > storageProperties.maxImageBytes()) {
            throw new BusinessRuleException("FILE_TOO_LARGE",
                    "The file must be at most " + (storageProperties.maxImageBytes() / 1024) + " KB");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BusinessRuleException("UPLOAD_FAILED", "The file could not be read. Please try again.");
        }
        String extension = startsWith(bytes, JPEG) ? "jpg" : startsWith(bytes, PNG) ? "png" : startsWith(bytes, PDF) ? "pdf" : null;
        if (extension == null) {
            throw new BusinessRuleException("UNSUPPORTED_FILE_TYPE", "Upload a JPEG, PNG or PDF file");
        }
        String key = "kyc/" + vendorId + "/" + UUID.randomUUID().toString().replace("-", "") + "." + extension;
        try {
            storage.store(key, new ByteArrayInputStream(bytes));
        } catch (IOException e) {
            log.error("Could not store KYC document of vendor {}: {}", vendorId, e.getMessage());
            throw new BusinessRuleException("UPLOAD_FAILED", "The file could not be saved. Please try again.");
        }
        VendorKycDocument document = documentRepository.findByVendorIdAndDocumentType(vendorId, type)
                .orElseGet(() -> VendorKycDocument.of(vendorId, type));
        String previousKey = document.getStorageKey();
        document.setDocumentNumber(trimToNull(documentNumber));
        document.setStorageKey(key);
        document.setContentType(contentType(extension));
        document.setSizeBytes(bytes.length);
        document.setOriginalFilename(trimToNull(file.getOriginalFilename()));
        document.setUploadedAt(clock.instant());
        documentRepository.save(document);
        if (previousKey != null) {
            deleteQuietly(previousKey);
        }
        // A changed document needs a new review.
        if (vendor.getKycStatus() != KycStatus.PENDING) {
            vendor.setKycStatus(KycStatus.PENDING);
            vendor.setKycReviewedAt(null);
        }
        return view(vendor);
    }

    @Transactional
    public KycView submit(Long vendorId) {
        VendorProfile vendor = vendor(vendorId);
        if (vendor.getKycStatus() == KycStatus.VERIFIED) {
            throw new BusinessRuleException("KYC_ALREADY_VERIFIED", "Your KYC is already verified");
        }
        List<VendorKycDocument> documents = documentRepository.findByVendorIdOrderByDocumentTypeAsc(vendorId);
        if (documents.stream().noneMatch(d -> d.getDocumentType().isIdentity())) {
            throw new BusinessRuleException("KYC_IDENTITY_REQUIRED", "Upload your PAN card or Aadhaar before submitting");
        }
        vendor.setKycStatus(KycStatus.SUBMITTED);
        vendor.setKycSubmittedAt(clock.instant());
        vendor.setKycRejectionReason(null);
        return view(vendor);
    }

    @Transactional
    public KycView verify(Long vendorId) {
        VendorProfile vendor = vendor(vendorId);
        if (vendor.getKycStatus() != KycStatus.SUBMITTED) {
            throw new BusinessRuleException("KYC_NOT_SUBMITTED", "Only submitted KYC can be verified (status is " + vendor.getKycStatus() + ")");
        }
        vendor.setKycStatus(KycStatus.VERIFIED);
        vendor.setKycRejectionReason(null);
        vendor.setKycReviewedAt(clock.instant());
        return view(vendor);
    }

    @Transactional
    public KycView reject(Long vendorId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new BusinessRuleException("REASON_REQUIRED", "A rejection reason is required");
        }
        VendorProfile vendor = vendor(vendorId);
        if (vendor.getKycStatus() != KycStatus.SUBMITTED && vendor.getKycStatus() != KycStatus.VERIFIED) {
            throw new BusinessRuleException("KYC_NOT_SUBMITTED", "Only submitted or verified KYC can be rejected");
        }
        vendor.setKycStatus(KycStatus.REJECTED);
        vendor.setKycRejectionReason(reason.trim().length() > 500 ? reason.trim().substring(0, 500) : reason.trim());
        vendor.setKycReviewedAt(clock.instant());
        return view(vendor);
    }

    @Transactional(readOnly = true)
    public StoredFile open(Long vendorId, Long documentId) {
        VendorKycDocument document = documentRepository.findByIdAndVendorId(documentId, vendorId)
                .orElseThrow(() -> new ResourceNotFoundException("KYC document", documentId));
        try {
            String name = document.getDocumentType().name().toLowerCase() + "." + document.getStorageKey()
                    .substring(document.getStorageKey().lastIndexOf('.') + 1);
            return new StoredFile(document.getContentType(), storage.size(document.getStorageKey()), name,
                    storage.open(document.getStorageKey()));
        } catch (IOException e) {
            throw new ResourceNotFoundException("KYC document", documentId);
        }
    }

    private KycView view(VendorProfile vendor) {
        return new KycView(vendor.getVendorId(), vendor.getKycStatus(), vendor.getKycRejectionReason(),
                vendor.getKycSubmittedAt(), vendor.getKycReviewedAt(),
                documentRepository.findByVendorIdOrderByDocumentTypeAsc(vendor.getVendorId()).stream()
                        .map(DocumentView::of).toList());
    }

    private VendorProfile vendor(Long vendorId) {
        return vendorRepository.findByVendorId(vendorId).orElseThrow(() -> new ResourceNotFoundException("Vendor", vendorId));
    }

    private void deleteQuietly(String key) {
        try {
            storage.delete(key);
        } catch (IOException e) {
            log.warn("Could not delete replaced KYC file {}: {}", key, e.getMessage());
        }
    }

    private static String contentType(String extension) {
        return switch (extension) {
            case "png" -> "image/png";
            case "pdf" -> "application/pdf";
            default -> "image/jpeg";
        };
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        return bytes.length >= prefix.length && Arrays.equals(Arrays.copyOf(bytes, prefix.length), prefix);
    }
}
