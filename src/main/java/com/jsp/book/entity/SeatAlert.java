package com.jsp.book.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Data;
import lombok.NoArgsConstructor;

@Entity
@Data
@NoArgsConstructor
public class SeatAlert {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long userId;
	private String userEmail;
	private Long showId;

	private String movieName;
	private String theaterName;
	private String showDate;
	private String showTiming;

	private int minSeats = 1;
	private String preferredCategory = "ANY"; // ANY, STANDARD, PREMIUM, VIP
	private boolean requireContiguous = true;

	private boolean active = true;
	private boolean triggered = false;
	private LocalDateTime createdAt;
}
