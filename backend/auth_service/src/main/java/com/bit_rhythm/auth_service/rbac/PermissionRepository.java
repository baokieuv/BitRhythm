package com.bit_rhythm.auth_service.rbac;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface PermissionRepository extends JpaRepository<Permission, Long>
{
    Optional<Permission> findByNameIgnoreCase(String name);

    boolean existsByNameIgnoreCaseAndIdNot(String name, Long id);

    boolean existsByNameIgnoreCase(String name);

    List<Permission> findAllByIdIn(List<Long> ids);

    Set<Permission> findAllByNameInIgnoreCase(List<String> names);

    @Query("SELECT p FROM Permission p WHERE " +
            "(:name IS NULL OR LOWER(p.name) LIKE LOWER(CONCAT('%', :name, '%'))) AND " +
            "(:description IS NULL OR LOWER(p.description) LIKE LOWER(CONCAT('%', :description, '%'))) AND " +
            "(:isDeleted IS NULL OR p.isDeleted = :isDeleted)")
    Page<Permission> searchPermissions(@Param("isDeleted") Integer isDeleted,
                                       @Param("name") String name,
                                       @Param("description") String description,
                                       Pageable pageable);
}
