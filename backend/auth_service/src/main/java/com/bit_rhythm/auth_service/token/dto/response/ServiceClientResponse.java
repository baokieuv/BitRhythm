package com.bit_rhythm.auth_service.token.dto.response;

import com.bit_rhythm.auth_service.rbac.dto.response.PermissionResponse;
import com.bit_rhythm.auth_service.token.ServiceClient;

import java.util.Set;

public record ServiceClientResponse(
        Long id,
        String clientId,
        String allowedAudiences,
        boolean isActive,
        Set<PermissionResponse> scopes
) {

    public static ServiceClientResponse from(ServiceClient client) {
        Set<PermissionResponse> scopes = client.getScopes().stream()
                .map(PermissionResponse::from)
                .collect(java.util.stream.Collectors.toSet());

        return new ServiceClientResponse(
                client.getId(),
                client.getClientId(),
                client.getAllowedAudiences(),
                client.getIsActive(),
                scopes
        );
    }
}
