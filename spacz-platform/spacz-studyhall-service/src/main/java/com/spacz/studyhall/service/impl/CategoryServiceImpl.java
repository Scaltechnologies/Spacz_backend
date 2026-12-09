package com.spacz.studyhall.service.impl;

import com.spacz.studyhall.audit.AuditEvents;
import com.spacz.studyhall.dto.category.CategoryHallRef;
import com.spacz.studyhall.dto.category.CategoryRequest;
import com.spacz.studyhall.dto.category.CategoryResponse;
import com.spacz.studyhall.entity.Category;
import com.spacz.studyhall.entity.StudyHall;
import com.spacz.studyhall.entity.StudyHallStatus;
import com.spacz.studyhall.entity.VendorStatus;
import com.spacz.studyhall.exception.DuplicateResourceException;
import com.spacz.studyhall.exception.ResourceNotFoundException;
import com.spacz.studyhall.repository.CategoryRepository;
import com.spacz.studyhall.repository.StudyHallRepository;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.service.CategoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CategoryServiceImpl implements CategoryService {

    private final CategoryRepository categoryRepository;
    private final StudyHallRepository studyHallRepository;
    private final AuditEvents auditEvents;

    @Override
    @Transactional(readOnly = true)
    public List<CategoryResponse> listActive() {
        return categoryRepository.findByActiveTrueOrderByDisplayOrderAscNameAsc().stream()
                .map(c -> toResponse(c, c.getHalls().stream().filter(CategoryServiceImpl::isLive).count()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<CategoryResponse> listAll() {
        return categoryRepository.findAllByOrderByDisplayOrderAscNameAsc().stream()
                .map(c -> toResponse(c, c.getHalls().size()))
                .toList();
    }

    @Override
    @Transactional
    public CategoryResponse create(AuthenticatedUser admin, CategoryRequest request) {
        String name = request.name().trim();
        if (categoryRepository.existsByNameIgnoreCase(name)) {
            throw new DuplicateResourceException("A category named " + name + " already exists");
        }
        Category category = Category.create(name);
        apply(category, request);
        Category saved = categoryRepository.saveAndFlush(category);
        auditEvents.record(admin, "CATEGORY_CREATED", "CATEGORY", saved.getId(), "Created category " + name);
        return toResponse(saved, 0);
    }

    @Override
    @Transactional
    public CategoryResponse update(AuthenticatedUser admin, Long id, CategoryRequest request) {
        Category category = find(id);
        String name = request.name().trim();
        if (categoryRepository.existsByNameIgnoreCaseAndIdNot(name, id)) {
            throw new DuplicateResourceException("A category named " + name + " already exists");
        }
        category.setName(name);
        apply(category, request);
        Category saved = categoryRepository.saveAndFlush(category);
        auditEvents.record(admin, "CATEGORY_UPDATED", "CATEGORY", id, "Updated category " + name);
        return toResponse(saved, saved.getHalls().size());
    }

    @Override
    @Transactional
    public void delete(AuthenticatedUser admin, Long id) {
        Category category = find(id);
        String name = category.getName();
        category.getHalls().forEach(h -> clearSpaceType(h, category));
        category.getHalls().clear();
        categoryRepository.delete(category);
        auditEvents.record(admin, "CATEGORY_DELETED", "CATEGORY", id, "Deleted category " + name);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CategoryHallRef> halls(Long id) {
        return refs(find(id));
    }

    @Override
    @Transactional
    public List<CategoryHallRef> replaceHalls(AuthenticatedUser admin, Long id, Set<Long> hallIds) {
        Category category = find(id);
        List<StudyHall> halls = hallIds.isEmpty() ? List.of() : studyHallRepository.findAllById(hallIds);
        Set<Long> missing = new TreeSet<>(hallIds);
        halls.forEach(h -> missing.remove(h.getId()));
        if (!missing.isEmpty()) {
            throw new ResourceNotFoundException("Unknown study hall IDs: " + missing);
        }
        category.getHalls().stream().filter(h -> !hallIds.contains(h.getId())).forEach(h -> clearSpaceType(h, category));
        category.getHalls().clear();
        category.getHalls().addAll(halls);
        categoryRepository.saveAndFlush(category);
        auditEvents.record(admin, "CATEGORY_HALLS_UPDATED", "CATEGORY", id,
                "Set " + halls.size() + " halls in category " + category.getName());
        return refs(category);
    }

    private static void apply(Category category, CategoryRequest request) {
        category.setDescription(StringUtils.hasText(request.description()) ? request.description().trim() : null);
        category.setIconUrl(StringUtils.hasText(request.iconUrl()) ? request.iconUrl().trim() : null);
        if (request.displayOrder() != null) {
            category.setDisplayOrder(request.displayOrder());
        }
        if (request.active() != null) {
            category.setActive(request.active());
        }
    }

    /** A hall taken out of the category its partner picked no longer claims to be that kind of space. */
    private static void clearSpaceType(StudyHall hall, Category category) {
        if (hall.getSpaceCategory() != null && hall.getSpaceCategory().getId().equals(category.getId())) {
            hall.setSpaceCategory(null);
        }
    }

    private static boolean isLive(StudyHall hall) {
        return hall.getStatus() == StudyHallStatus.ACTIVE && hall.getVendor() != null
                && (hall.getVendor().getStatus() == VendorStatus.APPROVED || hall.getVendor().getStatus() == VendorStatus.ACTIVE);
    }

    private static List<CategoryHallRef> refs(Category category) {
        return category.getHalls().stream()
                .sorted(Comparator.comparing(StudyHall::getName, String.CASE_INSENSITIVE_ORDER))
                .map(h -> new CategoryHallRef(h.getId(), h.getName(), h.getCity(), h.getStatus()))
                .collect(Collectors.toList());
    }

    private static CategoryResponse toResponse(Category c, long hallCount) {
        return new CategoryResponse(c.getId(), c.getName(), c.getDescription(), c.getIconUrl(), c.getDisplayOrder(),
                c.isActive(), hallCount);
    }

    private Category find(Long id) {
        return categoryRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Category", id));
    }
}
