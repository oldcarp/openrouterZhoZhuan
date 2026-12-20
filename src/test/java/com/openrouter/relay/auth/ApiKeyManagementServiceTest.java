package com.openrouter.relay.auth;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ApiKeyEntity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ApiKeyManagementServiceTest {

    private final ApiKeyRepository repository = mock(ApiKeyRepository.class);
    private final ApiKeyManagementService service = new ApiKeyManagementService(repository);

    @Test
    void listsOwnedKeysWithClampedPageSize() {
        ApiKeyEntity key = key("key-1", "user-1");
        when(repository.findByUserIdOrderByCreatedAtDesc(eq("user-1"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(key), PageRequest.of(0, 100), 1));

        Page<ApiKeyEntity> page = service.listOwned("user-1", 0, 500);

        assertThat(page.getContent()).extracting(ApiKeyEntity::getId).containsExactly("key-1");
        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).findByUserIdOrderByCreatedAtDesc(eq("user-1"), captor.capture());
        assertThat(captor.getValue().getPageSize()).isEqualTo(100);
    }

    @Test
    void revokesOwnedKeyAndRejectsOtherUsersKey() {
        ApiKeyEntity owned = key("key-1", "user-1");
        when(repository.findById("key-1")).thenReturn(Optional.of(owned));
        when(repository.save(any(ApiKeyEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ApiKeyEntity revoked = service.revokeOwned("user-1", "key-1");

        assertThat(revoked.isEnabled()).isFalse();
        assertThatThrownBy(() -> service.revokeOwned("user-2", "key-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(404));
    }

    @Test
    void updatesExpiryAndRateLimitAndValidatesRange() {
        ApiKeyEntity key = key("key-1", "user-1");
        when(repository.findById("key-1")).thenReturn(Optional.of(key));
        when(repository.save(any(ApiKeyEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        LocalDateTime expiry = LocalDateTime.now().plusDays(2);

        ApiKeyEntity updatedExpiry = service.updateExpiry("key-1", expiry);
        assertThat(updatedExpiry.getExpiresAt()).isEqualTo(expiry);

        ApiKeyEntity updatedLimit = service.updateRateLimit("key-1", 12);
        assertThat(updatedLimit.getRateLimitRpm()).isEqualTo(12);

        ApiKeyEntity cleared = service.updateExpiry("key-1", null);
        assertThat(cleared.getExpiresAt()).isNull();
        assertThatThrownBy(() -> service.updateRateLimit("key-1", -1))
                .isInstanceOf(ApiException.class);
    }

    private ApiKeyEntity key(String id, String userId) {
        ApiKeyEntity key = new ApiKeyEntity();
        key.setId(id);
        key.setUserId(userId);
        key.setEnabled(true);
        return key;
    }
}