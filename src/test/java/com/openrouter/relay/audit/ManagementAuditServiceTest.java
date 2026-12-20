package com.openrouter.relay.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.UserEntity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ManagementAuditServiceTest {

    private final ManagementAuditRepository repository = mock(ManagementAuditRepository.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ManagementAuditService service = new ManagementAuditService(repository, objectMapper);

    @Test
    void recordsActorTargetAndJsonDetails() {
        when(repository.save(any(ManagementAuditEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        MockHttpServletRequest request = new MockHttpServletRequest();
        UserEntity user = new UserEntity();
        user.setId("user-1");
        request.setAttribute("relay.user", user);
        ApiKeyEntity key = new ApiKeyEntity();
        key.setId("key-1");
        request.setAttribute("relay.apiKey", key);

        service.record(request, "api_key.revoke", "API_KEY", "key-2", Map.of("enabled", false));

        ArgumentCaptor<ManagementAuditEntity> captor = ArgumentCaptor.forClass(ManagementAuditEntity.class);
        verify(repository).save(captor.capture());
        ManagementAuditEntity saved = captor.getValue();
        assertThat(saved.getActorUserId()).isEqualTo("user-1");
        assertThat(saved.getActorApiKeyId()).isEqualTo("key-1");
        assertThat(saved.getAction()).isEqualTo("api_key.revoke");
        assertThat(saved.getTargetType()).isEqualTo("API_KEY");
        assertThat(saved.getTargetId()).isEqualTo("key-2");
        assertThat(service.details(saved)).containsEntry("enabled", false);
    }

    @Test
    void searchClampsPageSizeAndNormalizesBlankFilters() {
        when(repository.search(eq(null), eq(null), eq(null), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 100), 0));

        Page<ManagementAuditEntity> page = service.search(" ", " ", " ", 0, 500);

        assertThat(page.getSize()).isEqualTo(100);
        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).search(eq(null), eq(null), eq(null), captor.capture());
        assertThat(captor.getValue().getPageSize()).isEqualTo(100);
    }
}