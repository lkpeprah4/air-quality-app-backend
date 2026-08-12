package com.airly.repository;

import com.airly.entity.FavoriteLocation;
import com.airly.entity.Location;
import com.airly.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FavoriteLocationRepository extends JpaRepository<FavoriteLocation, Long> {
    List<FavoriteLocation> findByUserOrderBySavedAtDesc(User user);
    Optional<FavoriteLocation> findByIdAndUser(Long id, User user);
    boolean existsByUserAndLocation(User user, Location location);
}
