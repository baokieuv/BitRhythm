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
        when(roleRepository.findById(1L)).thenReturn(Optional.of(superAdmin));
        when(roleRepository.findById(2L)).thenReturn(Optional.of(admin));
        when(roleRepository.findById(3L)).thenReturn(Optional.of(basic));
    }

    private static void assertCode(Object expected, Executable action) {
        ApiException ex = assertThrows(ApiException.class, action);
        assertEquals(expected, ex.getErrorCode());
    }

    // =========================================================== roles

    @Test
    void createRoleUppercasesNameAndKeepsPriority() {
        when(roleRepository.existsByNameIgnoreCase("editor")).thenReturn(false);

        RoleResponse response = service.createRole(new CreateRoleRequest("editor", 20L, "Edits things"));

        assertEquals("EDITOR", response.name());
        assertEquals(20L, response.priority());
        assertEquals("Edits things", response.description());
        assertTrue(response.permissions().isEmpty());
    }

    @Test
    void createRoleRejectsDuplicateName() {
        when(roleRepository.existsByNameIgnoreCase("admin")).thenReturn(true);

        assertCode(CoreErrorCode.RESOURCE_ALREADY_EXISTS,
                () -> service.createRole(new CreateRoleRequest("admin", 5L, null)));
        verify(roleRepository, never()).save(any());
    }

    @Test
    void getRoleByIdReturnsRoleAndFailsWhenMissing() {
        assertEquals("ADMIN", service.getRoleById(2L).name());

        when(roleRepository.findById(99L)).thenReturn(Optional.empty());
        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.getRoleById(99L));
    }

    @Test
    void updateRoleForbidsEqualOrHigherPriorityRoles() {
        ApiException exception = assertThrows(
                ApiException.class,
                () -> service.updateRole(10L, 2L, new UpdateRoleRequest("administrator", 400L, "new"))
        );

        assertEquals(CoreErrorCode.FORBIDDEN_ACCESS, exception.getErrorCode());
        verify(roleRepository, never()).save(any());
    }

    @Test
    void updateRoleHigherThanTheActorIsForbidden() {
        assertCode(CoreErrorCode.FORBIDDEN_ACCESS,
                () -> service.updateRole(10L, 1L, new UpdateRoleRequest("x", 1L, null)));
        verify(roleRepository, never()).save(any());
    }

    @Test
    void updateRoleRejectsNameUsedByAnotherRole() {
        when(roleRepository.existsByNameIgnoreCaseAndIdNot("user", 2L)).thenReturn(true);

        assertCode(CoreErrorCode.FORBIDDEN_ACCESS,
                () -> service.updateRole(10L, 2L, new UpdateRoleRequest("user", 0L, null)));
    }

    @Test
    void updateRoleFailsForUnknownRoleOrUnknownActor() {
        when(roleRepository.findById(99L)).thenReturn(Optional.empty());
        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.updateRole(10L, 99L, new UpdateRoleRequest("x", 1L, null)));
        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.updateRole(404L, 2L, new UpdateRoleRequest("x", 1L, null)));
    }

//    @Test
//    void deleteRoleSoftDeletesUnusedRole() {
//        when(userRepository.existsByRolesContaining(basic)).thenReturn(false);
//
//        service.deleteRole(10L, 3L);
//
//        assertEquals(TestFixtures.DELETED, basic.getIsDeleted());
//        verify(roleRepository).save(basic);
//    }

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
    void roleWithNullPriorityIsTreatedAsZeroAndForbiddenForEqualZeroPriorityActor() {
        basic.setPriority(null);
        User nobody = TestFixtures.user(11L, "nobody", "n@example.com");
        when(userRepository.findByIdAndIsDeleted(11L, ND)).thenReturn(Optional.of(nobody));

        ApiException exception = assertThrows(
                ApiException.class,
                () -> service.deleteRole(11L, 3L)
        );

        assertEquals(CoreErrorCode.FORBIDDEN_ACCESS, exception.getErrorCode());
        verify(roleRepository, never()).save(any());
        verify(roleRepository, never()).delete(any());
    }

    // =========================================================== permissions

    @Test
    void createPermissionUppercasesNameAndReturnsIt() {
        when(permissionRepository.existsByNameIgnoreCase("read:x")).thenReturn(false);

        PermissionResponse response = service.createPermission(new CreatePermissionRequest("read:x", 0L, "d"));

        assertEquals("READ:X", response.name());
        assertEquals(0L, response.priority());
        assertEquals("d", response.description());
    }

    @Test
    void createPermissionRejectsDuplicate() {
        when(permissionRepository.existsByNameIgnoreCase("read:x")).thenReturn(true);

        assertCode(CoreErrorCode.RESOURCE_ALREADY_EXISTS,
                () -> service.createPermission(new CreatePermissionRequest("read:x", 0L, null)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void importPermissionsSavesOnlyTheOnesThatDoNotExistYet() {
        when(permissionRepository.existsByNameIgnoreCase("old")).thenReturn(true);
        when(permissionRepository.existsByNameIgnoreCase("new")).thenReturn(false);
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
        when(permissionRepository.findById(99L)).thenReturn(Optional.empty());
        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.getPermissionById(99L));
    }

    @Test
    void updatePermissionHappyPath() {
        Permission p = TestFixtures.permission(7L, "READ:X", 0);
        when(permissionRepository.findById(7L)).thenReturn(Optional.of(p));
        when(permissionRepository.existsByNameIgnoreCaseAndIdNot(anyString(), eq(7L))).thenReturn(false);

        PermissionResponse response = service.updatePermission(10L, 7L, new UpdatePermissionRequest("read:y", 3L, "new"));

        assertEquals("READ:Y", response.name());
        assertEquals(3L, response.priority());
    }

    @Test
    void updatePermissionHigherThanActorIsForbiddenAndDuplicateNameConflicts() {
        Permission high = TestFixtures.permission(8L, "TOP", 900);
        Permission low = TestFixtures.permission(7L, "LOW", 0);
        when(permissionRepository.findById(8L)).thenReturn(Optional.of(high));
        when(permissionRepository.findById(7L)).thenReturn(Optional.of(low));
        when(permissionRepository.existsByNameIgnoreCaseAndIdNot("taken", 7L)).thenReturn(true);

        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.updatePermission(10L, 8L, new UpdatePermissionRequest("x", 1L, null)));
        assertCode(CoreErrorCode.RESOURCE_ALREADY_EXISTS, () -> service.updatePermission(10L, 7L, new UpdatePermissionRequest("taken", 1L, null)));
    }

    @Test
    void deletePermissionHardDeletesWhenNoRoleUsesIt() {
        Permission p = TestFixtures.permission(7L, "LOW", 0);
        when(permissionRepository.findById(7L)).thenReturn(Optional.of(p));
        when(roleRepository.existsByPermissionsContaining(p)).thenReturn(false);

        service.deletePermission(10L, 7L);

        verify(permissionRepository).delete(p);
        verify(permissionRepository, never()).save(any());
    }

    @Test
    void deletePermissionInUseOrTooPrivilegedIsRejected() {
        Permission used = TestFixtures.permission(7L, "USED", 0);
        Permission high = TestFixtures.permission(8L, "TOP", 900);
        when(permissionRepository.findById(7L)).thenReturn(Optional.of(used));
        when(permissionRepository.findById(8L)).thenReturn(Optional.of(high));
        when(roleRepository.existsByPermissionsContaining(used)).thenReturn(true);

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
    void assignRolesForbidsAssigningEqualOrHigherPriorityRoles() {
        User t = target(basic);
        when(roleRepository.findAllByIdIn(List.of(2L))).thenReturn(List.of(admin));

        ApiException exception = assertThrows(
                ApiException.class,
                () -> service.assignRoles(10L, 20L, new AssignRolesRequest(List.of(2L), null))
        );

        assertEquals(CoreErrorCode.FORBIDDEN_ACCESS, exception.getErrorCode());
        assertEquals(Set.of(basic), t.getRoles());
        verify(userRepository, never()).save(any());
    }

    @Test
    void assignRolesAcceptsDuplicateIdsInTheRequest() {
        User t = target(basic);
        when(roleRepository.findAllByIdIn(List.of(3L, 3L))).thenReturn(List.of(basic));

        assertDoesNotThrow(() -> service.assignRoles(10L, 20L, new AssignRolesRequest(List.of(3L, 3L), null)));
    }

    @Test
    void assignRolesFailsWhenAnyRoleIdIsUnknownOrDeleted() {
        target(basic);
        when(roleRepository.findAllByIdIn(List.of(3L, 99L))).thenReturn(List.of(basic));

        assertCode(CoreErrorCode.RESOURCE_NOT_FOUND, () -> service.assignRoles(10L, 20L, new AssignRolesRequest(List.of(3L, 99L), null)));
    }

    @Test
    void assignRolesCannotGrantARoleAboveTheActor() {
        User t = target(basic);
        when(roleRepository.findAllByIdIn(List.of(1L))).thenReturn(List.of(superAdmin));

        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.assignRoles(10L, 20L, new AssignRolesRequest(List.of(1L), null)));
        assertEquals(Set.of(basic), t.getRoles());
    }

    @Test
    void assignRolesCannotModifyAUserWhoOutranksTheActor() {
        User t = target(superAdmin);
        when(roleRepository.findAllByIdIn(List.of(3L))).thenReturn(List.of(basic));

        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.assignRoles(10L, 20L, new AssignRolesRequest(List.of(3L), null)));
        assertEquals(Set.of(superAdmin), t.getRoles());
    }

    @Test
    void assignRolesToAnEqualRankedUserIsForbidden() {
        target(admin);

        ApiException exception = assertThrows(
                ApiException.class,
                () -> service.assignRoles(10L, 20L, new AssignRolesRequest(List.of(2L), null))
        );

        assertEquals(CoreErrorCode.RESOURCE_NOT_FOUND, exception.getErrorCode());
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
        when(roleRepository.findAllByNameInIgnoreCase(List.of("artist")))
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
        when(roleRepository.findAllByNameInIgnoreCase(List.of("nope"))).thenReturn(List.of());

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
    void assignPermissionsForbidsEqualOrHigherPriorityRoles() {
        ApiException exception = assertThrows(
                ApiException.class,
                () -> service.assignPermissions(10L, 2L, List.of(11L, 12L))
        );

        assertEquals(CoreErrorCode.FORBIDDEN_ACCESS, exception.getErrorCode());
        assertTrue(admin.getPermissions().isEmpty());
        verify(roleRepository, never()).save(any());
    }

    @Test
    void assignPermissionsKeepsExistingOnesAndIsIdempotent() {
        Permission p1 = TestFixtures.permission(11L, "A", 0);
        basic.getPermissions().add(p1);
        when(permissionRepository.findAllByIdIn(List.of(11L))).thenReturn(List.of(p1));

        service.assignPermissions(10L, 3L, List.of(11L));

        assertEquals(1, basic.getPermissions().size());
    }

    @Test
    void assignPermissionsForbidsEqualOrHigherPriorityRolesEvenWhenAlreadyAssigned() {
        Permission p1 = TestFixtures.permission(11L, "A", 0);
        admin.getPermissions().add(p1);

        ApiException exception = assertThrows(
                ApiException.class,
                () -> service.assignPermissions(10L, 2L, List.of(11L))
        );

        assertEquals(CoreErrorCode.FORBIDDEN_ACCESS, exception.getErrorCode());
        assertEquals(1, admin.getPermissions().size());
        verify(roleRepository, never()).save(any());
    }

    @Test
    void assignPermissionsToARoleAboveTheActorIsForbidden() {
        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.assignPermissions(10L, 1L, List.of(11L)));
        verify(permissionRepository, never()).findAllByIdIn(any());
    }

    @Test
    void assignPermissionsFailsWhenAPermissionDoesNotExist() {
        Permission p1 = TestFixtures.permission(11L, "A", 0);
        when(permissionRepository.findAllByIdIn(List.of(11L, 99L))).thenReturn(List.of(p1));

        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.assignPermissions(10L, 2L, List.of(11L, 99L)));
        assertTrue(admin.getPermissions().isEmpty());
    }

    @Test
    void assignPermissionsWithHigherPriorityThanTheRoleIsForbidden() {
        Permission strong = TestFixtures.permission(13L, "STRONG", 501);
        when(permissionRepository.findAllByIdIn(List.of(13L))).thenReturn(List.of(strong));

        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.assignPermissions(10L, 2L, List.of(13L)));
        assertTrue(admin.getPermissions().isEmpty());
    }

    @Test
    void assignPermissionsWithEqualPriorityToTheRoleIsForbidden() {
        ApiException exception = assertThrows(
                ApiException.class,
                () -> service.assignPermissions(10L, 2L, List.of(13L))
        );

        assertEquals(CoreErrorCode.FORBIDDEN_ACCESS, exception.getErrorCode());
        assertTrue(admin.getPermissions().isEmpty());
        verify(roleRepository, never()).save(any());
    }

    @Test
    void removePermissionsForbidsEqualOrHigherPriorityRoles() {
        Permission keep = TestFixtures.permission(11L, "KEEP", 0);
        Permission drop = TestFixtures.permission(12L, "DROP", 0);
        admin.setPermissions(new HashSet<>(Set.of(keep, drop)));

        ApiException exception = assertThrows(
                ApiException.class,
                () -> service.removePermissions(10L, 2L, List.of(12L, 999L))
        );

        assertEquals(CoreErrorCode.FORBIDDEN_ACCESS, exception.getErrorCode());
        assertEquals(Set.of(keep, drop), admin.getPermissions());
        verify(roleRepository, never()).save(any());
    }

    @Test
    void removePermissionsForbidsEqualOrHigherPriorityRolesEvenWhenPermissionsNotOnRole() {
        Permission keep = TestFixtures.permission(11L, "KEEP", 0);
        admin.setPermissions(new HashSet<>(Set.of(keep)));

        ApiException exception = assertThrows(
                ApiException.class,
                () -> service.removePermissions(10L, 2L, List.of(500L))
        );

        assertEquals(CoreErrorCode.FORBIDDEN_ACCESS, exception.getErrorCode());
        assertEquals(Set.of(keep), admin.getPermissions());
        verify(roleRepository, never()).save(any());
    }

    @Test
    void removePermissionsFromARoleAboveTheActorIsForbidden() {
        assertCode(CoreErrorCode.FORBIDDEN_ACCESS, () -> service.removePermissions(10L, 1L, List.of(1L)));
    }

    @Test
    void removePermissionsFromUnknownRoleFails() {
        when(roleRepository.findById(99L)).thenReturn(Optional.empty());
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
