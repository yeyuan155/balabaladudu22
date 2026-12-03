package com.tablehub.repo;

import com.tablehub.domain.AppUser;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<AppUser, Long> {

    Optional<AppUser> findByUsername(String username);

    boolean existsByUsername(String username);

    List<AppUser> findByRoleOrderByIdAsc(String role);

    List<AppUser> findAllByOrderByIdAsc();
}
