package com.spacz.user.dto;

import com.spacz.user.entity.UserDocument;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(description = "An admin's verification decision on a student's ID proof")
public record DocumentReviewRequest(
        @NotNull UserDocument.VerificationStatus status,
        @Schema(description = "Required when REJECTED; shown to the student") @Size(max = 300) String note,
        @Schema(description = "Auth account ID of the reviewing admin (set by admin-service)") Long reviewerId) {

    @AssertTrue(message = "a reason is required to reject a document")
    @Schema(hidden = true)
    public boolean isNoteValid() {
        return status != UserDocument.VerificationStatus.REJECTED || (note != null && !note.isBlank());
    }
}
