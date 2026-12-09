package com.spacz.studyhall.dto.hall;

/** The kind of space a hall is: one of the categories from GET /api/categories. */
public record SpaceTypeRef(Long id, String name, String iconUrl) {
}
