package com.bit_rhythm.auth_service.token;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.admin.dto.request.ServiceClientRegisterRequest;
import com.bit_rhythm.auth_service.common.exception.AuthCode;
import com.bit_rhythm.auth_service.rbac.Permission;
import com.bit_rhythm.auth_service.rbac.PermissionRepository;
import com.bit_rhythm.auth_service.token.dto.response.CreatedClient;
import com.bit_rhythm.auth_service.token.dto.response.ServiceClientResponse;
import com.bit_rhythm.core.exception.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ServiceClientServiceTest {

    @Mock private ServiceClientRepository clientRepository;
    @Mock private PermissionRepository permissionRepository;
    @Mock private PasswordEncoder passwordEncoder;

    private ServiceClientService service;

    @BeforeEach
    void setUp() {
        service = new ServiceClientService(clientRepository, permissionRepository, passwordEncoder);
    }

    private ServiceClientRegisterRequest request() {
        return new ServiceClientRegisterRequest("orders", List.of("orders:read"), List.of("auth-service", "payments"));
    }

    @Test
    void registerCreatesClientAndReturnsTheSecretOnce() {
        Permission read = TestFixtures.permission(1L, "orders:read", 0);
        when(clientRepository.existsByClientIdAndIsDeleted("orders", TestFixtures.NOT_DELETED)).thenReturn(false);
        when(passwordEncoder.encode(anyString())).thenAnswer(i -> "hash:" + i.getArgument(0));
        when(permissionRepository.findAllByNameInIgnoreCase(List.of("orders:read")))
                .thenReturn(Set.of(read));

        CreatedClient created = service.register(request());

        ArgumentCaptor<ServiceClient> saved = ArgumentCaptor.forClass(ServiceClient.class);
        verify(clientRepository).save(saved.capture());
        ServiceClient client = saved.getValue();

        assertEquals("orders", created.clientId());
        assertEquals(43, created.clientSecret().length());            // 32 random bytes, base64url, no padding
        assertTrue(created.clientSecret().matches("[A-Za-z0-9_-]+"));
        assertEquals("hash:" + created.clientSecret(), client.getClientSecretHash());
        assertNotEquals(created.clientSecret(), client.getClientSecretHash());
        assertEquals("orders", client.getClientId());
        assertEquals("auth-service payments", client.getAllowedAudiences());
        assertEquals(Set.of(read), client.getScopes());
        assertTrue(client.getIsActive());
    }

    @Test
    void registerRejectsDuplicateClientId() {
        when(clientRepository.existsByClientIdAndIsDeleted("orders", TestFixtures.NOT_DELETED)).thenReturn(true);

        ApiException ex = assertThrows(ApiException.class, () -> service.register(request()));

        assertEquals(AuthCode.CLIENT_ALREADY_EXISTS, ex.getErrorCode());
        verify(clientRepository, never()).save(any());
        verifyNoInteractions(passwordEncoder);
    }

    @Test
    void registerIgnoresUnknownScopesSilently() {
        when(clientRepository.existsByClientIdAndIsDeleted(anyString(), any())).thenReturn(false);
        when(passwordEncoder.encode(anyString())).thenReturn("h");
        when(permissionRepository.findAllByNameInIgnoreCase(any())).thenReturn(Set.of());

        service.register(request());

        ArgumentCaptor<ServiceClient> saved = ArgumentCaptor.forClass(ServiceClient.class);
        verify(clientRepository).save(saved.capture());
        assertTrue(saved.getValue().getScopes().isEmpty());
    }

    @Test
    void registerWithNoAudiencesStoresEmptyString() {
        when(clientRepository.existsByClientIdAndIsDeleted(anyString(), any())).thenReturn(false);
        when(passwordEncoder.encode(anyString())).thenReturn("h");
        when(permissionRepository.findAllByNameInIgnoreCase(any())).thenReturn(Set.of());

        service.register(new ServiceClientRegisterRequest("c", List.of(), List.of()));

        ArgumentCaptor<ServiceClient> saved = ArgumentCaptor.forClass(ServiceClient.class);
        verify(clientRepository).save(saved.capture());
        assertEquals("", saved.getValue().getAllowedAudiences());
    }

    @Test
    void generatedSecretsAreUnique() {
        when(clientRepository.existsByClientIdAndIsDeleted(anyString(), any())).thenReturn(false);
        when(passwordEncoder.encode(anyString())).thenReturn("h");
        when(permissionRepository.findAllByNameInIgnoreCase(any())).thenReturn(Set.of());

        assertNotEquals(service.register(request()).clientSecret(), service.register(request()).clientSecret());
    }

    @Test
    void searchReturnsOnlyNonDeletedClients() {
        ServiceClient c = TestFixtures.serviceClient("orders", "auth-service");
        when(clientRepository.findAllByIsDeleted(TestFixtures.NOT_DELETED)).thenReturn(List.of(c));

        assertEquals(Stream.of(c).map(ServiceClientResponse::from).toList(), service.searchServiceClients());
    }

    @Test
    void rotateSecretReplacesTheHashAndReturnsTheNewSecret() {
        ServiceClient client = TestFixtures.serviceClient("orders", "auth-service");
        when(clientRepository.findByClientIdAndIsDeleted("orders", TestFixtures.NOT_DELETED)).thenReturn(Optional.of(client));
        when(passwordEncoder.encode(anyString())).thenAnswer(i -> "hash:" + i.getArgument(0));

        String secret = service.rotateSecret("orders");

        assertEquals(43, secret.length());
        assertEquals("hash:" + secret, client.getClientSecretHash());
        verify(clientRepository).save(client);
    }

    @Test
    void rotateSecretOfUnknownClientFails() {
        when(clientRepository.findByClientIdAndIsDeleted("ghost", TestFixtures.NOT_DELETED)).thenReturn(Optional.empty());

        assertThrows(IllegalArgumentException.class, () -> service.rotateSecret("ghost"));
        verify(clientRepository, never()).save(any());
    }

    @Test
    void deactivateDisablesAndSoftDeletesTheClient() {
        ServiceClient client = TestFixtures.serviceClient("orders", "auth-service");
        when(clientRepository.findByClientIdAndIsDeleted("orders", TestFixtures.NOT_DELETED)).thenReturn(Optional.of(client));

        service.deactivate("orders");

        assertFalse(client.getIsActive());
        assertEquals(TestFixtures.DELETED, client.getIsDeleted());
        verify(clientRepository).save(client);
    }

    @Test
    void deactivateUnknownClientFails() {
        when(clientRepository.findByClientIdAndIsDeleted("ghost", TestFixtures.NOT_DELETED)).thenReturn(Optional.empty());
        assertThrows(IllegalArgumentException.class, () -> service.deactivate("ghost"));
    }
}
