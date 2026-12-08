package com.spacz.studyhall.dto.category;

import com.spacz.studyhall.entity.StudyHallStatus;

public record CategoryHallRef(Long id, String name, String city, StudyHallStatus status) {
}
