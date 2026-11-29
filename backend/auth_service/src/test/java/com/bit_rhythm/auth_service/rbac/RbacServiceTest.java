package com.bit_rhythm.auth_service.rbac;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.rbac.dto.request.AssignRolesRequest;
import com.bit_rhythm.auth_service.rbac.dto.request.CreatePermissionRequest;
import com.bit_rhythm.auth_service.rbac.dto.request.CreateRoleRequest;
import com.bit_rhythm.auth_service.rbac.dto.request.UpdatePermissionRequest;
import com.bit_rhythm.auth_service.rbac.dto.request.UpdateRoleRequest;
import com.bit_rhythm.auth_service.rbac.dto.response.PermissionResponse;
import com.bit_rhythm.auth_service.rbac.dto.response.RoleResponse;
import com.bit_rhythm.auth_service.user.User;
import com.bit_rhythm.auth_service.user.UserRepository;
import com.bit_rhythm.core.exception.ApiException;
import com.bit_rhythm.core.exception.CoreErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * RBAC rules: a caller may only touch roles / permissions / users whose priority is
 * lower than or equal to the highest role priority the caller holds.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RbacServiceTest {

    private static final Integer ND = TestFixtures.NOT_DELETED;

    @Mock private RoleRepository roleRepository;
    @Mock private UserRepository userRepository;
    @Mock private PermissionRepository permissionRepository;

    private RbacService service;

    private Role superAdmin;
    private Role admin;
    private Role basic;
    private User actor;        // ADMIN, priority 500

    @BeforeEach
    void setUp() {
        service = new RbacService(roleRepository, userRepository, permissionRepository);
        superAdmin = TestFixtures.role(1L, "SUPER_ADMIN", 1000);
        admin = TestFixtures.role(2L, "ADMIN", 500);
        basic = TestFixtures.role(3L, "USER", 1);

        actor = TestFixtures.user(10L, "boss", "boss@example.com");
        actor.getRoles().add(admin);
        when(userRepository.findByIdAndIsDeleted(10L, ND)).thenReturn(Optional.of(actor));

        when(roleRepository.save(any(Role.class))).thenAnswer(i -> i.getArgument(0));
        when(permissionRepository.save(any(Permission.class))).thenAnswer(i -> TestFixtures.stamp(i.getArgument(0)));
        when(roleRepository.findByIdAndIsDeleted(1L, ND)).thenReturn(Optional.of(superAdmin));
        when(roleRepository.findByIdAndIsDeleted(2L, ND)).thenReturn(Optional.of(admin));
        when(roleRepository.findByIdAndIsDeleted(3L, ND)).thenReturn(Optional.of(basic));
    }

    private static void assertCode(Object expected, Executable action) {
        ApiException ex = assertThrows(ApiException.class, action);
        assertEquals(expected, ex.getErrorCode());
    }

    // =========================================================== roles

    @Test
    void createRoleUppercasesNameAndKeepsPriority() {
        when(roleRepository.existsByNameIgnoreCaseAndIsDeleted("editor", ND)).thenReturn(false);

        RoleResponse response = service.createRole(new CreateRoleRequest("editor", 20L, "Edits things"));

        assertEquals("EDITOR", response.name());
        assertEquals(20L, response.priority());
        assertEquals("Edits things", response.description());
        assertTrue(response.permissions().isEmpty());
    }

    @Test
    void createRoleRejectsDuplicateName() {
        when(roleRepository.existsByNameIgnoreCaseAndIsDeleted("admin", ND)).thenReturn(true);

        assertCode(CoreErrorCode.RESOURCE_ALREADY_EXISTS,
                () -> service.createRole(new CreateRoleRequest("admin", 5L, null)));
        verify(roleRepository, never()).save(any());
    }

    @Test
    void getRoleByIdReturnsRoleAndFailsWhenMissing() {
        assertEquals("ADMIN", service.getRoleById(2L).name());

        when(roleRepository.findByIdAndIsDeleted(99L, ND)).thenReturn(Optional.empty());
        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.getRoleById(99L));
    }

    @Test
    void updateRoleAllowsEqualOrLowerPriorityRoles() {
        when(roleRepository.existsByNameIgnoreCaseAndIdNotAndIsDeleted(anyString(), anyLong(), any())).thenReturn(false);

        RoleResponse response = service.updateRole(10L, 2L, new UpdateRoleRequest("administrator", 400L, "new"));

        assertEquals("ADMINISTRATOR", response.name());
        assertEquals(400L, response.priority());
    }

    @Test
    void updateRoleHigherThanTheActorIsForbidden() {
        assertCode(CoreErrorCode.FORBIDDEN_ACCESS,
                () -> service.updateRole(10L, 1L, new UpdateRoleRequest("x", 1L, null)));
        verify(roleRepository, never()).save(any());
    }

    @Test
    void updateRoleRejectsNameUsedByAnotherRole() {
        when(roleRepository.existsByNameIgnoreCaseAndIdNotAndIsDeleted("user", 2L, ND)).thenReturn(true);

        assertCode(CoreErrorCode.RESOURCE_ALREADY_EXISTS,
                () -> service.updateRole(10L, 2L, new UpdateRoleRequest("user", 1L, null)));
    }

    @Test
    void updateRoleFailsForUnknownRoleOrUnknownActor() {
        when(roleRepository.findByIdAndIsDeleted(99L, ND)).thenReturn(Optional.empty());
        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.updateRole(10L, 99L, new UpdateRoleRequest("x", 1L, null)));
        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.updateRole(404L, 2L, new UpdateRoleRequest("x", 1L, null)));
    }

    @Test
    void deleteRoleSoftDeletesUnusedRole() {
        when(userRepository.existsByRolesContaining(basic)).thenReturn(false);

        service.deleteRole(10L, 3L);

        assertEquals(TestFixtures.DELETED, basic.getIsDeleted());
        verify(roleRepository).save(basic);
    }

    @Test
    void deleteRoleInUseIsRejected() {
        when(userRepository.existsByRolesContaining(basic)).thenReturn(true);

        assertCode(CoreErrorCode.RESOURCE_IN_USE, () -> service.deleteRole(10L, 3L));
        assertEquals(TestFixtures.NOT_DELETED, basic.getIsDeleted());
    }

    @Test
    void deleteRoleHigherThanActorIsForbidden() {
        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.deleteRole(10L, 1L));
        verify(userRepository, never()).existsByRolesContaining(any());
    }

    @Test
    void actorWithoutAnyRoleHasPriorityZeroAndCanOnlyTouchPriorityZeroRoles() {
        User nobody = TestFixtures.user(11L, "nobody", "n@example.com");
        when(userRepository.findByIdAndIsDeleted(11L, ND)).thenReturn(Optional.of(nobody));

        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.deleteRole(11L, 3L));
    }

    @Test
    void roleWithNullPriorityIsTreatedAsZero() {
        basic.setPriority(null);
        User nobody = TestFixtures.user(11L, "nobody", "n@example.com");
        when(userRepository.findByIdAndIsDeleted(11L, ND)).thenReturn(Optional.of(nobody));

        assertDoesNotThrow(() -> service.deleteRole(11L, 3L));
    }

    // =========================================================== permissions

    @Test
    void createPermissionUppercasesNameAndReturnsIt() {
        when(permissionRepository.existsByNameIgnoreCaseAndIsDeleted("read:x", ND)).thenReturn(false);

        PermissionResponse response = service.createPermission(new CreatePermissionRequest("read:x", 0L, "d"));

        assertEquals("READ:X", response.name());
        assertEquals(0L, response.priority());
        assertEquals("d", response.description());
    }

    @Test
    void createPermissionRejectsDuplicate() {
        when(permissionRepository.existsByNameIgnoreCaseAndIsDeleted("read:x", ND)).thenReturn(true);

        assertCode(CoreErrorCode.RESOURCE_ALREADY_EXISTS,
                () -> service.createPermission(new CreatePermissionRequest("read:x", 0L, null)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void importPermissionsSavesOnlyTheOnesThatDoNotExistYet() {
        when(permissionRepository.existsByNameIgnoreCaseAndIsDeleted("old", ND)).thenReturn(true);
        when(permissionRepository.existsByNameIgnoreCaseAndIsDeleted("new", ND)).thenReturn(false);
        when(permissionRepository.saveAll(anyList())).thenAnswer(i -> {
            List<Permission> list = i.getArgument(0);
            list.forEach(TestFixtures::stamp);
            return list;
        });

        List<PermissionResponse> imported = service.importPermissions(List.of(
                new CreatePermissionRequest("old", 0L, null), new CreatePermissionRequest("new", 0L, null)));

        assertEquals(1, imported.size());
        assertEquals("NEW", imported.get(0).name());
    }

    @Test
    void importPermissionsWithEmptyListSavesNothing() {
        when(permissionRepository.saveAll(anyList())).thenReturn(List.of());

        assertTrue(service.importPermissions(List.of()).isEmpty());
    }

    @Test
    void getPermissionByIdFailsWhenMissing() {
        when(permissionRepository.findByIdAndIsDeleted(99L, ND)).thenReturn(Optional.empty());
        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.getPermissionById(99L));
    }

    @Test
    void updatePermissionHappyPath() {
        Permission p = TestFixtures.permission(7L, "READ:X", 0);
        when(permissionRepository.findByIdAndIsDeleted(7L, ND)).thenReturn(Optional.of(p));
        when(permissionRepository.existsByNameIgnoreCaseAndIdNotAndIsDeleted(anyString(), eq(7L), any())).thenReturn(false);

        PermissionResponse response = service.updatePermission(10L, 7L, new UpdatePermissionRequest("read:y", 3L, "new"));

        assertEquals("READ:Y", response.name());
        assertEquals(3L, response.priority());
    }

    @Test
    void updatePermissionHigherThanActorIsForbiddenAndDuplicateNameConflicts() {
        Permission high = TestFixtures.permission(8L, "TOP", 900);
        Permission low = TestFixtures.permission(7L, "LOW", 0);
        when(permissionRepository.findByIdAndIsDeleted(8L, ND)).thenReturn(Optional.of(high));
        when(permissionRepository.findByIdAndIsDeleted(7L, ND)).thenReturn(Optional.of(low));
        when(permissionRepository.existsByNameIgnoreCaseAndIdNotAndIsDeleted("taken", 7L, ND)).thenReturn(true);

        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.updatePermission(10L, 8L, new UpdatePermissionRequest("x", 1L, null)));
        assertCode(CoreErrorCode.RESOURCE_ALREADY_EXISTS, () -> service.updatePermission(10L, 7L, new UpdatePermissionRequest("taken", 1L, null)));
    }

    @Test
    void deletePermissionSoftDeletesWhenNoRoleUsesIt() {
        Permission p = TestFixtures.permission(7L, "LOW", 0);
        when(permissionRepository.findByIdAndIsDeleted(7L, ND)).thenReturn(Optional.of(p));
        when(roleRepository.existsByPermissionsContainingAndIsDeleted(p, ND)).thenReturn(false);

        service.deletePermission(10L, 7L);

        assertEquals(TestFixtures.DELETED, p.getIsDeleted());
        verify(permissionRepository).save(p);
    }

    @Test
    void deletePermissionInUseOrTooPrivilegedIsRejected() {
        Permission used = TestFixtures.permission(7L, "USED", 0);
        Permission high = TestFixtures.permission(8L, "TOP", 900);
        when(permissionRepository.findByIdAndIsDeleted(7L, ND)).thenReturn(Optional.of(used));
        when(permissionRepository.findByIdAndIsDeleted(8L, ND)).thenReturn(Optional.of(high));
        when(roleRepository.existsByPermissionsContainingAndIsDeleted(used, ND)).thenReturn(true);

        assertCode(CoreErrorCode.RESOURCE_IN_USE, () -> service.deletePermission(10L, 7L));
        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.deletePermission(10L, 8L));
        assertEquals(TestFixtures.NOT_DELETED, used.getIsDeleted());
    }

    // =========================================================== assign roles to a user (admin API)

    private User target(Role... roles) {
        User t = TestFixtures.user(20L, "target", "t@example.com");
        t.getRoles().addAll(List.of(roles));
        when(userRepository.findByIdAndIsDeleted(20L, ND)).thenReturn(Optional.of(t));
        return t;
    }

    @Test
    void assignRolesReplacesTheUsersRoles() {
        User t = target(basic);
        when(roleRepository.findAllByIdInAndIsDeleted(List.of(2L), ND)).thenReturn(List.of(admin));

        service.assignRoles(10L, 20L, new AssignRolesRequest(List.of(2L), null));

        assertEquals(Set.of(admin), t.getRoles());
        verify(userRepository).save(t);
    }

    @Test
    void assignRolesAcceptsDuplicateIdsInTheRequest() {
        User t = target(basic);
        when(roleRepository.findAllByIdInAndIsDeleted(List.of(3L, 3L), ND)).thenReturn(List.of(basic));

        assertDoesNotThrow(() -> service.assignRoles(10L, 20L, new AssignRolesRequest(List.of(3L, 3L), null)));
    }

    @Test
    void assignRolesFailsWhenAnyRoleIdIsUnknownOrDeleted() {
        target(basic);
        when(roleRepository.findAllByIdInAndIsDeleted(List.of(3L, 99L), ND)).thenReturn(List.of(basic));

        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.assignRoles(10L, 20L, new AssignRolesRequest(List.of(3L, 99L), null)));
    }

    @Test
    void assignRolesCannotGrantARoleAboveTheActor() {
        User t = target(basic);
        when(roleRepository.findAllByIdInAndIsDeleted(List.of(1L), ND)).thenReturn(List.of(superAdmin));

        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.assignRoles(10L, 20L, new AssignRolesRequest(List.of(1L), null)));
        assertEquals(Set.of(basic), t.getRoles());
    }

    @Test
    void assignRolesCannotModifyAUserWhoOutranksTheActor() {
        User t = target(superAdmin);
        when(roleRepository.findAllByIdInAndIsDeleted(List.of(3L), ND)).thenReturn(List.of(basic));

        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.assignRoles(10L, 20L, new AssignRolesRequest(List.of(3L), null)));
        assertEquals(Set.of(superAdmin), t.getRoles());
    }

    @Test
    void assignRolesToAnEqualRankedUserIsAllowed() {
        target(admin);
        when(roleRepository.findAllByIdInAndIsDeleted(List.of(2L), ND)).thenReturn(List.of(admin));

        assertDoesNotThrow(() -> service.assignRoles(10L, 20L, new AssignRolesRequest(List.of(2L), null)));
    }

    @Test
    void assignRolesFailsForUnknownTargetUser() {
        when(userRepository.findByIdAndIsDeleted(404L, ND)).thenReturn(Optional.empty());

        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.assignRoles(10L, 404L, new AssignRolesRequest(List.of(3L), null)));
    }

    // =========================================================== assign roles (internal, by name)

    @Test
    void internalAssignRolesAddsNamedRolesAndKeepsExistingOnes() {
        User t = target(basic);
        when(roleRepository.findAllByNameInIgnoreCaseAndIsDeleted(List.of("artist"), ND))
                .thenReturn(List.of(TestFixtures.role(4L, "ARTIST", 10)));

        service.assignRoles(20L, new AssignRolesRequest(null, List.of("artist")));

        assertEquals(2, t.getRoles().size());
        assertTrue(t.getRoles().contains(basic));
        assertTrue(t.getRoles().stream().anyMatch(r -> "ARTIST".equals(r.getName())));
        verify(userRepository).save(t);
    }

    @Test
    void internalAssignRolesIgnoresUnknownRoleNamesSilently() {
        User t = target(basic);
        when(roleRepository.findAllByNameInIgnoreCaseAndIsDeleted(List.of("nope"), ND)).thenReturn(List.of());

        service.assignRoles(20L, new AssignRolesRequest(null, List.of("nope")));

        assertEquals(Set.of(basic), t.getRoles());
    }

    @Test
    void internalAssignRolesFailsForUnknownUser() {
        when(userRepository.findByIdAndIsDeleted(404L, ND)).thenReturn(Optional.empty());

        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.assignRoles(404L, new AssignRolesRequest(null, List.of("x"))));
    }

    // =========================================================== role <-> permission assignments

    @Test
    void assignPermissionsAddsThemToTheRole() {
        Permission p1 = TestFixtures.permission(11L, "A", 0);
        Permission p2 = TestFixtures.permission(12L, "B", 100);
        when(permissionRepository.findAllByIdInAndIsDeleted(List.of(11L, 12L), ND)).thenReturn(List.of(p1, p2));

        service.assignPermissions(10L, 2L, List.of(11L, 12L));

        assertEquals(Set.of(p1, p2), admin.getPermissions());
        verify(roleRepository).save(admin);
    }

    @Test
    void assignPermissionsKeepsExistingOnesAndIsIdempotent() {
        Permission p1 = TestFixtures.permission(11L, "A", 0);
        admin.getPermissions().add(p1);
        when(permissionRepository.findAllByIdInAndIsDeleted(List.of(11L), ND)).thenReturn(List.of(p1));

        service.assignPermissions(10L, 2L, List.of(11L));

        assertEquals(1, admin.getPermissions().size());
    }

    @Test
    void assignPermissionsToARoleAboveTheActorIsForbidden() {
        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.assignPermissions(10L, 1L, List.of(11L)));
        verify(permissionRepository, never()).findAllByIdInAndIsDeleted(any(), any());
    }

    @Test
    void assignPermissionsFailsWhenAPermissionDoesNotExist() {
        Permission p1 = TestFixtures.permission(11L, "A", 0);
        when(permissionRepository.findAllByIdInAndIsDeleted(List.of(11L, 99L), ND)).thenReturn(List.of(p1));

        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.assignPermissions(10L, 2L, List.of(11L, 99L)));
        assertTrue(admin.getPermissions().isEmpty());
    }

    @Test
    void assignPermissionsWithHigherPriorityThanTheRoleIsForbidden() {
        Permission strong = TestFixtures.permission(13L, "STRONG", 501);
        when(permissionRepository.findAllByIdInAndIsDeleted(List.of(13L), ND)).thenReturn(List.of(strong));

        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.assignPermissions(10L, 2L, List.of(13L)));
        assertTrue(admin.getPermissions().isEmpty());
    }

    @Test
    void assignPermissionsWithEqualPriorityToTheRoleIsAllowed() {
        Permission same = TestFixtures.permission(13L, "SAME", 500);
        when(permissionRepository.findAllByIdInAndIsDeleted(List.of(13L), ND)).thenReturn(List.of(same));

        assertDoesNotThrow(() -> service.assignPermissions(10L, 2L, List.of(13L)));
    }

    @Test
    void removePermissionsRemovesOnlyTheListedOnes() {
        Permission keep = TestFixtures.permission(11L, "KEEP", 0);
        Permission drop = TestFixtures.permission(12L, "DROP", 0);
        admin.setPermissions(new HashSet<>(Set.of(keep, drop)));

        service.removePermissions(10L, 2L, List.of(12L, 999L));

        assertEquals(Set.of(keep), admin.getPermissions());
        verify(roleRepository).save(admin);
    }

    @Test
    void removePermissionsNotOnTheRoleIsANoOp() {
        Permission keep = TestFixtures.permission(11L, "KEEP", 0);
        admin.setPermissions(new HashSet<>(Set.of(keep)));

        service.removePermissions(10L, 2L, List.of(500L));

        assertEquals(Set.of(keep), admin.getPermissions());
    }

    @Test
    void removePermissionsFromARoleAboveTheActorIsForbidden() {
        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.removePermissions(10L, 1L, List.of(1L)));
    }

    @Test
    void removePermissionsFromUnknownRoleFails() {
        when(roleRepository.findByIdAndIsDeleted(99L, ND)).thenReturn(Optional.empty());
        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.removePermissions(10L, 99L, List.of(1L)));
    }

    // =========================================================== role <-> permission response mapping

    @Test
    void roleResponseListsItsPermissions() {
        admin.getPermissions().add(TestFixtures.permission(11L, "READ:X", 0));

        RoleResponse response = service.getRoleById(2L);

        assertEquals(1, response.permissions().size());
        assertEquals("READ:X", response.permissions().get(0).name());
    }

    @Test
    void searchMethodsMapPages() {
        var roleSearch = mock(com.bit_rhythm.auth_service.rbac.dto.request.RoleSearchRequest.class);
        var permSearch = mock(com.bit_rhythm.auth_service.rbac.dto.request.PermissionSearchRequest.class);
        var pageable = org.springframework.data.domain.PageRequest.of(0, 10);
        when(roleSearch.toPageable()).thenReturn(pageable);
        when(permSearch.toPageable()).thenReturn(pageable);
        when(roleRepository.searchRoles(eq(ND), any(), any(), eq(pageable)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(admin)));
        when(permissionRepository.searchPermissions(eq(ND), any(), any(), eq(pageable)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(TestFixtures.permission(1L, "P", 0))));

        assertEquals("ADMIN", service.getAllRoles(roleSearch).getContent().get(0).name());
        assertEquals("P", service.getAllPermissions(permSearch).getContent().get(0).name());
    }
}
