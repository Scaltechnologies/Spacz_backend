package com.spacz.studyhall.controller;

import com.spacz.studyhall.config.OpenApiConfig;
import com.spacz.studyhall.dto.category.CategoryHallRef;
import com.spacz.studyhall.dto.category.CategoryHallsRequest;
import com.spacz.studyhall.dto.category.CategoryRequest;
import com.spacz.studyhall.dto.category.CategoryResponse;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.service.CategoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/categories")
@RequiredArgsConstructor
@Tag(name = "Categories (kinds of space)", description = "Public reads, ADMIN writes. Filter halls with GET /api/studyhalls?categoryId=")
@ApiErrorResponses
public class CategoryController {

    private final CategoryService categoryService;

    @GetMapping
    @Operation(summary = "Active categories in display order (hallCount = live halls)")
    public List<CategoryResponse> list() {
        return categoryService.listActive();
    }

    @GetMapping("/all")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "All categories incl. inactive (admin; hallCount = all tagged halls)",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public List<CategoryResponse> all() {
        return categoryService.listAll();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Create a category", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public CategoryResponse create(@AuthenticationPrincipal AuthenticatedUser admin, @Valid @RequestBody CategoryRequest request) {
        return categoryService.create(admin, request);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Update a category", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public CategoryResponse update(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id,
                                   @Valid @RequestBody CategoryRequest request) {
        return categoryService.update(admin, id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Delete a category (halls are kept, only their tags go)", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public void delete(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id) {
        categoryService.delete(admin, id);
    }

    @GetMapping("/{id}/halls")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Halls tagged into the category, any status (admin)", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public List<CategoryHallRef> halls(@PathVariable Long id) {
        return categoryService.halls(id);
    }

    @PutMapping("/{id}/halls")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Replace the category's halls", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public List<CategoryHallRef> replaceHalls(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long id,
                                              @Valid @RequestBody CategoryHallsRequest request) {
        return categoryService.replaceHalls(admin, id, request.hallIds());
    }
}
