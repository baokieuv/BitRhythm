package com.bit_rhythm.auth_service.admin;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.admin.dto.request.UpdateUserRolesRequest;
import com.bit_rhythm.auth_service.admin.dto.request.UpdateUserStatusRequest;
import com.bit_rhythm.auth_service.admin.dto.request.UserSearchRequest;
import com.bit_rhythm.auth_service.admin.dto.response.AdminUserResponse;
import com.bit_rhythm.auth_service.common.enums.RevokeReason;
import com.bit_rhythm.auth_service.common.enums.UserStatus;
import com.bit_rhythm.auth_service.rbac.Role;
import com.bit_rhythm.auth_service.rbac.RoleRepository;
import com.bit_rhythm.auth_service.token.RefreshTokenService;
import com.bit_rhythm.auth_service.user.User;
import com.bit_rhythm.auth_service.user.UserRepository;
import com.bit_rhythm.core.exception.ApiException;
import com.bit_rhythm.core.exception.CoreErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdminServiceTest {

    private static final Integer ND = TestFixtures.NOT_DELETED;

    @Mock private UserRepository userRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private RefreshTokenService refreshTokenService;

    private AdminService service;
    private User user;

    @BeforeEach
    void setUp() {
        service = new AdminService(userRepository, roleRepository, refreshTokenService);
        user = TestFixtures.alice();
        when(userRepository.findById(42L)).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
    }

    private static void assertNotFound(org.junit.jupiter.api.function.Executable action) {
        ApiException ex = assertThrows(ApiException.class, action);
        assertEquals(CoreErrorCode.RESOURCE_NOT_FOUND, ex.getErrorCode());
    }

    // ------------------------------------------------------------ search / get

    private UserSearchRequest search(String query, String status) {
        UserSearchRequest request = mock(UserSearchRequest.class);
        when(request.getQuery()).thenReturn(query);
        when(request.getStatus()).thenReturn(status);
        when(request.toPageable()).thenReturn(PageRequest.of(0, 20));
        return request;
    }

    @Test
    void searchUppercasesStatusAndTrimsTheQuery() {
        when(userRepository.search(eq(ND), eq("ali"), eq("ACTIVE"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(user)));

        Page<AdminUserResponse> page = service.searchUsers(search("  ali ", "active"));

        assertEquals(1, page.getTotalElements());
        assertEquals("alice", page.getContent().get(0).username());
    }

    @Test
    void searchTurnsBlankQueryAndMissingStatusIntoNulls() {
        when(userRepository.search(eq(ND), isNull(), isNull(), any(Pageable.class))).thenReturn(Page.empty());

        assertTrue(service.searchUsers(search("   ", null)).isEmpty());
        assertTrue(service.searchUsers(search(null, null)).isEmpty());
        verify(userRepository, times(2)).search(eq(ND), isNull(), isNull(), any(Pageable.class));
    }

    @Test
    void getUserMapsAllFields() {
        user.getRoles().add(TestFixtures.role(1L, "USER", 1));
        user.setFailedLoginAttempts(2);

        AdminUserResponse response = service.getUser(42L);

        assertEquals(42L, response.id());
        assertEquals("alice@example.com", response.email());
        assertEquals(2, response.failedLoginAttempts());
        assertEquals(List.of("USER"), response.roles());
        assertTrue(response.emailVerified());
    }

    @Test
    void getUserFailsForMissingOrSoftDeletedUser() {
        assertNotFound(() -> service.getUser(999L));

        user.setIsDeleted(TestFixtures.DELETED);
        assertNotFound(() -> service.getUser(42L));
    }

    // ------------------------------------------------------------ updateStatus

    @Test
    void lockingSetsAFifteenMinuteLockAndRevokesSessions() {
        LocalDateTime before = LocalDateTime.now();

        AdminUserResponse response = service.updateStatus(42L, new UpdateUserStatusRequest(UserStatus.LOCKED));

        assertEquals("LOCKED", response.status());
        assertFalse(user.getLockedUntil().isBefore(before.plusMinutes(15)));
        verify(refreshTokenService).revokeAll(42L, RevokeReason.ROTATED);
    }

    @Test
    void lockingKeepsAnExistingFutureLockUntil() {
        LocalDateTime future = LocalDateTime.now().plusHours(3);
        user.setLockedUntil(future);

        service.updateStatus(42L, new UpdateUserStatusRequest(UserStatus.LOCKED));

        assertEquals(future, user.getLockedUntil());
    }

    @Test
    void lockingRenewsAnExpiredLock() {
        user.setLockedUntil(LocalDateTime.now().minusHours(1));

        service.updateStatus(42L, new UpdateUserStatusRequest(UserStatus.LOCKED));

        assertTrue(user.getLockedUntil().isAfter(LocalDateTime.now()));
    }

    @Test
    void disablingClearsLockFieldsAndRevokesSessions() {
        user.setLockedUntil(LocalDateTime.now().plusMinutes(5));
        user.setFailedLoginAttempts(4);

        service.updateStatus(42L, new UpdateUserStatusRequest(UserStatus.DISABLED));

        assertEquals("DISABLED", user.getStatus());
        assertNull(user.getLockedUntil());
        assertEquals(0, user.getFailedLoginAttempts());
        verify(refreshTokenService).revokeAll(42L, RevokeReason.ROTATED);
    }

    @Test
    void activatingClearsLockFieldsWithoutRevokingSessions() {
        user.setStatus(UserStatus.LOCKED.name());
        user.setLockedUntil(LocalDateTime.now().plusMinutes(5));
        user.setFailedLoginAttempts(5);

        service.updateStatus(42L, new UpdateUserStatusRequest(UserStatus.ACTIVE));

        assertEquals("ACTIVE", user.getStatus());
        assertNull(user.getLockedUntil());
        assertEquals(0, user.getFailedLoginAttempts());
        verifyNoInteractions(refreshTokenService);
    }

    @Test
    void pendingVerificationStatusDoesNotRevokeSessions() {
        service.updateStatus(42L, new UpdateUserStatusRequest(UserStatus.PENDING_VERIFICATION));
        verifyNoInteractions(refreshTokenService);
    }

    @Test
    void updateStatusOfUnknownUserFailsWithoutSideEffects() {
        assertNotFound(() -> service.updateStatus(999L, new UpdateUserStatusRequest(UserStatus.DISABLED)));
        verify(userRepository, never()).save(any());
        verifyNoInteractions(refreshTokenService);
    }

    // ------------------------------------------------------------ unlock

    @Test
    void unlockResetsStatusLockAndCounter() {
        user.setStatus(UserStatus.LOCKED.name());
        user.setLockedUntil(LocalDateTime.now().plusMinutes(10));
        user.setFailedLoginAttempts(5);

        AdminUserResponse response = service.unlock(42L);

        assertEquals("ACTIVE", response.status());
        assertNull(response.lockedUntil());
        assertEquals(0, response.failedLoginAttempts());
    }

    @Test
    void unlockOfUnknownUserFails() {
        assertNotFound(() -> service.unlock(999L));
    }

    // ------------------------------------------------------------ roles

    @Test
    void updateRolesReplacesRolesAndRevokesSessions() {
        Role admin = TestFixtures.role(2L, "ADMIN", 500);
        user.getRoles().add(TestFixtures.role(3L, "USER", 1));
        when(roleRepository.findAllByIdInAndIsDeleted(List.of(2L), ND)).thenReturn(List.of(admin));

        AdminUserResponse response = service.updateRoles(42L, new UpdateUserRolesRequest(List.of(2L)));

        assertEquals(List.of("ADMIN"), response.roles());
        assertEquals(Set.of(admin), user.getRoles());
        verify(refreshTokenService).revokeAll(42L, RevokeReason.ROTATED);
    }

    @Test
    void updateRolesWithDuplicateIdsIsAccepted() {
        Role admin = TestFixtures.role(2L, "ADMIN", 500);
        when(roleRepository.findAllByIdInAndIsDeleted(List.of(2L, 2L), ND)).thenReturn(List.of(admin));

        assertDoesNotThrow(() -> service.updateRoles(42L, new UpdateUserRolesRequest(List.of(2L, 2L))));
    }

    @Test
    void updateRolesWithAnUnknownRoleFailsAndChangesNothing() {
        Role keep = TestFixtures.role(3L, "USER", 1);
        user.getRoles().add(keep);
        when(roleRepository.findAllByIdInAndIsDeleted(List.of(2L, 99L), ND))
                .thenReturn(List.of(TestFixtures.role(2L, "ADMIN", 500)));

        assertNotFound(() -> service.updateRoles(42L, new UpdateUserRolesRequest(List.of(2L, 99L))));

        assertEquals(Set.of(keep), user.getRoles());
        verify(userRepository, never()).save(any());
        verifyNoInteractions(refreshTokenService);
    }

    // ------------------------------------------------------------ delete / revoke

    @Test
    void deleteUserSoftDeletesDisablesAndRevokesSessions() {
        service.deleteUser(42L);

        assertEquals(TestFixtures.DELETED, user.getIsDeleted());
        assertEquals("DISABLED", user.getStatus());
        verify(userRepository).save(user);
        verify(refreshTokenService).revokeAll(42L, RevokeReason.ROTATED);
    }

    @Test
    void deletingTheSameUserTwiceFailsTheSecondTime() {
        service.deleteUser(42L);
        assertNotFound(() -> service.deleteUser(42L));
    }

    @Test
    void deleteUnknownUserFails() {
        assertNotFound(() -> service.deleteUser(999L));
        verifyNoInteractions(refreshTokenService);
    }

    @Test
    void revokeSessionsRevokesEveryToken() {
        service.revokeSessions(42L);
        verify(refreshTokenService).revokeAll(42L, RevokeReason.ROTATED);
    }

    @Test
    void revokeSessionsOfUnknownUserFails() {
        assertNotFound(() -> service.revokeSessions(999L));
        verifyNoInteractions(refreshTokenService);
    }
}
