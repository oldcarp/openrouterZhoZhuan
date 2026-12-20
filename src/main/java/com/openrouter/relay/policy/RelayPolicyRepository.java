package com.openrouter.relay.policy;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RelayPolicyRepository extends JpaRepository<RelayPolicyEntity, String> {

    Optional<RelayPolicyEntity> findByScopeTypeAndScopeId(PolicyScope scopeType, String scopeId);

    List<RelayPolicyEntity> findAllByOrderByScopeTypeAscScopeIdAsc();
}