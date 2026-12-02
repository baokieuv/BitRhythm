package com.bit_rhythm.auth_service.user;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.auth.dto.request.RegisterRequest;
import com.bit_rhythm.auth_service.common.enums.UserStatus;
import com.bit_rhythm.auth_service.common.exception.AuthCode;
import com.bit_rhythm.auth_service.common.exception.AuthException;
import com.bit_rhythm.auth_service.rbac.Role;
import com.bit_rhythm.auth_service.rbac.RoleRepository;
import com.bit_rhythm.core.exception.ApiException;
import com.bit_rhythm.core.exception.CoreErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private RoleRepository roleRepository;

    private UserService service;

    @BeforeEach
    void setUp() {
        service = new UserService(userRepository, passwordEncoder, roleRepository);
    }

    // ------------------------------------------------------------ register

    @Test
    void registerCreatesPendingUnverifiedUserWithHashedPasswordAndUserRole() {
        Role userRole = TestFixtures.role(1L, "USER", 1);
        when(userRepository.existsByEmailIgnoreCaseAndIsDeleted("alice@example.com", TestFixtures.NOT_DELETED)).thenReturn(false);
        when(roleRepository.findByNameIgnoreCase("USER")).thenReturn(Optional.of(userRole));
        when(passwordEncoder.encode("a-very-secure-password")).thenReturn("hashed");
        when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
        LocalDateTime before = LocalDateTime.now();

        User saved = service.register(new RegisterRequest("alice", "alice@example.com", "a-very-secure-password"));

        assertEquals("alice", saved.getUsername());
        assertEquals("alice@example.com", saved.getEmail());
        assertEquals("hashed", saved.getPasswordHash());
        assertEquals(UserStatus.PENDING_VERIFICATION.name(), saved.getStatus());
        assertFalse(saved.getEmailVerified());
        assertFalse(saved.getMfaEnabled());
        assertEquals(0, saved.getFailedLoginAttempts());
        assertEquals(0L, saved.getVersion());
        assertFalse(saved.getPasswordChangedAt().isBefore(before));
        assertEquals(1, saved.getRoles().size());
        assertTrue(saved.getRoles().contains(userRole));
    }

    @Test
    void registerTrimsUsernameAndNormalisesEmailToLowerCase() {
        when(userRepository.existsByEmailIgnoreCaseAndIsDeleted("alice@example.com", TestFixtures.NOT_DELETED)).thenReturn(false);
        when(roleRepository.findByNameIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(passwordEncoder.encode(anyString())).thenReturn("h");
        when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));

        User saved = service.register(new RegisterRequest("  alice  ", "  Alice@Example.COM ", "a-very-secure-password"));

        assertEquals("alice", saved.getUsername());
        assertEquals("alice@example.com", saved.getEmail());
    }

    @Test
    void registerRejectsAnEmailThatIsAlreadyTaken() {
        when(userRepository.existsByEmailIgnoreCaseAndIsDeleted("alice@example.com", TestFixtures.NOT_DELETED)).thenReturn(true);

        AuthException ex = assertThrows(AuthException.class,
                () -> service.register(new RegisterRequest("alice", "alice@example.com", "a-very-secure-password")));

        assertEquals(AuthCode.USER_ALREADY_EXISTS, ex.getErrorCode());
        verify(userRepository, never()).save(any());
        verifyNoInteractions(passwordEncoder);
    }

    @Test
    void registerStillWorksWhenTheDefaultUserRoleIsMissing() {
        when(userRepository.existsByEmailIgnoreCaseAndIsDeleted(anyString(), anyInt())).thenReturn(false);
        when(roleRepository.findByNameIgnoreCase("USER")).thenReturn(Optional.empty());
        when(passwordEncoder.encode(anyString())).thenReturn("h");
        when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));

        User saved = service.register(new RegisterRequest("alice", "a@b.com", "a-very-secure-password"));

        assertTrue(saved.getRoles().isEmpty());
    }

    @Test
    void registerNeverStoresTheRawPassword() {
        when(userRepository.existsByEmailIgnoreCaseAndIsDeleted(anyString(), anyInt())).thenReturn(false);
        when(roleRepository.findByNameIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(passwordEncoder.encode("a-very-secure-password")).thenReturn("hashed");
        when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));

        service.register(new RegisterRequest("alice", "a@b.com", "a-very-secure-password"));

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        assertNotEquals("a-very-secure-password", captor.getValue().getPasswordHash());
    }

    // ------------------------------------------------------------ lookups

    @Test
    void identifierWithAtSignIsLookedUpByEmail() {
        User user = TestFixtures.alice();
        when(userRepository.findByEmailIgnoreCase("alice@example.com")).thenReturn(Optional.of(user));

        assertEquals(Optional.of(user), service.findOptionalByIdentifier("alice@example.com"));
        verify(userRepository, never()).findByUsernameIgnoreCase(anyString());
    }

    @Test
    void identifierWithoutAtSignIsLookedUpByUsername() {
        User user = TestFixtures.alice();
        when(userRepository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(user));

        assertEquals(Optional.of(user), service.findOptionalByIdentifier("alice"));
        verify(userRepository, never()).findByEmailIgnoreCase(anyString());
    }

    @Test
    void identifierIsTrimmed() {
        User user = TestFixtures.alice();
        when(userRepository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(user));

        assertTrue(service.findOptionalByIdentifier("  alice \n").isPresent());
    }

    @Test
    void unknownIdentifierIsEmpty() {
        when(userRepository.findByUsernameIgnoreCase("ghost")).thenReturn(Optional.empty());
        assertTrue(service.findOptionalByIdentifier("ghost").isEmpty());
    }

    @Test
    void softDeletedUsersAreHiddenFromIdentifierLookup() {
        User deleted = TestFixtures.alice();
        deleted.setIsDeleted(TestFixtures.DELETED);
        when(userRepository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(deleted));

        assertTrue(service.findOptionalByIdentifier("alice").isEmpty());
    }

    @Test
    void findOptionalByEmailTrimsAndHidesDeletedUsers() {
        User user = TestFixtures.alice();
        when(userRepository.findByEmailIgnoreCase("alice@example.com")).thenReturn(Optional.of(user));
        assertTrue(service.findOptionalByEmail(" alice@example.com ").isPresent());

        user.setIsDeleted(TestFixtures.DELETED);
        assertTrue(service.findOptionalByEmail("alice@example.com").isEmpty());
    }

    @Test
    void findByIdReturnsTheUser() {
        User user = TestFixtures.alice();
        when(userRepository.findById(42L)).thenReturn(Optional.of(user));
        assertSame(user, service.findById(42L));
    }

    @Test
    void findByIdThrowsNotFoundWhenMissing() {
        when(userRepository.findById(99L)).thenReturn(Optional.empty());

        ApiException ex = assertThrows(ApiException.class, () -> service.findById(99L));
        assertEquals(CoreErrorCode.RESOURCE_NOT_FOUND, ex.getErrorCode());
    }

    @Test
    void findByIdThrowsNotFoundWhenSoftDeleted() {
        User user = TestFixtures.alice();
        user.setIsDeleted(TestFixtures.DELETED);
        when(userRepository.findById(42L)).thenReturn(Optional.of(user));

        ApiException ex = assertThrows(ApiException.class, () -> service.findById(42L));
        assertEquals(CoreErrorCode.RESOURCE_NOT_FOUND, ex.getErrorCode());
    }

    // ------------------------------------------------------------ password

    @Test
    void updatePasswordHashesStampsAndSaves() {
        User user = TestFixtures.alice();
        when(passwordEncoder.encode("new-password-123")).thenReturn("new-hash");
        LocalDateTime before = LocalDateTime.now();

        service.updatePassword(user, "new-password-123");

        assertEquals("new-hash", user.getPasswordHash());
        assertFalse(user.getPasswordChangedAt().isBefore(before));
        verify(userRepository).save(user);
    }
}
