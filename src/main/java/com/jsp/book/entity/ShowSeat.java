package com.jsp.book.entity;

import java.time.LocalDateTime;
import java.util.Objects;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import lombok.Data;
import lombok.NoArgsConstructor;

@Entity
@Data
@NoArgsConstructor
public class ShowSeat {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.EAGER)
	private Seat seat;

	private boolean booked;

	private Long lockedByUserId;

	private LocalDateTime lockExpiresAt;

	public boolean isLockedActive() {
		return lockedByUserId != null && lockExpiresAt != null && lockExpiresAt.isAfter(LocalDateTime.now());
	}

	public boolean isLockedByOther(Long viewerUserId) {
		return isLockedActive() && !Objects.equals(lockedByUserId, viewerUserId);
	}

	public boolean isAvailableFor(Long userId) {
		return !booked && !isLockedByOther(userId);
	}
}
