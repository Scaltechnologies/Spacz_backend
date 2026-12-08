package com.spacz.studyhall.dto.category;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.Set;

/** Replaces the category's halls with exactly these (an empty set clears it). */
public record CategoryHallsRequest(@NotNull @Size(max = 2000) Set<@NotNull Long> hallIds) {
}
