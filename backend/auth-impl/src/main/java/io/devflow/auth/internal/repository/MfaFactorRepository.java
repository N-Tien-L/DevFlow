package io.devflow.auth.internal.repository;

import io.devflow.auth.internal.entity.MfaFactorEntity;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MfaFactorRepository extends JpaRepository<MfaFactorEntity, UUID> {}
