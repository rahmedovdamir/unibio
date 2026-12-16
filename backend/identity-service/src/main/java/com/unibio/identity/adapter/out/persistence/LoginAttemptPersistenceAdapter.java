package com.unibio.identity.adapter.out.persistence;

import com.unibio.identity.application.port.out.LoginAttemptRepository;
import com.unibio.identity.domain.model.LoginAttempt;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class LoginAttemptPersistenceAdapter implements LoginAttemptRepository {

    private final LoginAttemptSpringDataRepository repository;

    @Override
    public Optional<LoginAttempt> findByStateHashForUpdate(String stateHash) {
        return repository.findByStateHashForUpdate(stateHash).map(LoginAttemptPersistenceMapper::toDomain);
    }

    @Override
    public LoginAttempt save(LoginAttempt attempt) {
        return LoginAttemptPersistenceMapper.toDomain(
                repository.save(LoginAttemptPersistenceMapper.toEntity(attempt)));
    }
}
