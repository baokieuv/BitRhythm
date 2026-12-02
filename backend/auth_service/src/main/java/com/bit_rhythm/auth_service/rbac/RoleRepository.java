package com.bit_rhythm.auth_service.rbac;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface RoleRepository extends JpaRepository<Role, Long> {
    boolean existsByNameIgnoreCaseAndIdNot(String name, Long id);

    boolean existsByNameIgnoreCase(String name);

    Optional<Role> findByNameIgnoreCase(String name);

    List<Role> findAllByNameInIgnoreCase(List<String> names);

    boolean existsByPermissionsContaining(Permission permission);

    List<Role> findAllByIdIn(List<Long> ids);

    @Query("SELECT r FROM Role r WHERE r.isDeleted = :status " +
            "AND (:name IS NULL OR LOWER(r.name) LIKE LOWER(CONCAT('%', :name, '%'))) " +
            "AND (:description IS NULL OR LOWER(r.description) LIKE LOWER(CONCAT('%', :description, '%')))")
    Page<Role> searchRoles(@Param("status") Integer status,
                           @Param("name") String name,
                           @Param("description") String description,
                           Pageable pageable);
}
