package com.jsp.book.repository;

import java.time.LocalDate;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.jsp.book.entity.Movie;

public interface MovieRepository extends JpaRepository<Movie, Long> {
	boolean existsByNameAndReleaseDate(String name, LocalDate releaseDate);
	boolean existsByNameIgnoreCase(String name);
	Optional<Movie> findByNameIgnoreCase(String name);
}
