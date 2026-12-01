package com.jsp.book.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Data;
import lombok.NoArgsConstructor;

@Entity
@Data
@NoArgsConstructor
public class MovieReview {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long movieId;
	private Long userId;
	private String userName;

	private int rating; // 1 to 5

	@Column(length = 1000)
	private String comment;

	private boolean spoiler;
	private boolean verifiedWatcher;
	private LocalDateTime createdAt;
}
