package com.spacz.studyhall.dto.category;

/**
 * @param hallCount halls tagged into the category (any status); the public list counts live halls only.
 */
public record CategoryResponse(Long id, String name, String description, String iconUrl, int displayOrder,
                               boolean active, long hallCount) {
}
