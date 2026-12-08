package com.spacz.studyhall.service;

import com.spacz.studyhall.dto.category.CategoryHallRef;
import com.spacz.studyhall.dto.category.CategoryRequest;
import com.spacz.studyhall.dto.category.CategoryResponse;
import com.spacz.studyhall.security.AuthenticatedUser;

import java.util.List;
import java.util.Set;

/**
 * Space categories shown on the student home screen.
 */
public interface CategoryService {

    /** Active categories in display order; hallCount counts live (publicly visible) halls. */
    List<CategoryResponse> listActive();

    /** Every category, including inactive ones (admin). */
    List<CategoryResponse> listAll();

    CategoryResponse create(AuthenticatedUser admin, CategoryRequest request);

    CategoryResponse update(AuthenticatedUser admin, Long id, CategoryRequest request);

    /** Hard delete: only the category and its hall tags go; halls are untouched. */
    void delete(AuthenticatedUser admin, Long id);

    List<CategoryHallRef> halls(Long id);

    List<CategoryHallRef> replaceHalls(AuthenticatedUser admin, Long id, Set<Long> hallIds);
}
