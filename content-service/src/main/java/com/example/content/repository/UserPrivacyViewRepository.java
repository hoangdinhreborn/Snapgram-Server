package com.example.content.repository;

import com.example.content.entity.UserPrivacyView;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.UUID;

public interface UserPrivacyViewRepository extends JpaRepository<UserPrivacyView, UUID> {

    @Query("SELECT u.userId FROM UserPrivacyView u WHERE u.isPrivate = true")
    List<UUID> findPrivateUserIds();
}
