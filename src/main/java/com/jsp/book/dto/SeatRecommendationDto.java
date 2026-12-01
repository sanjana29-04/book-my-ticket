package com.jsp.book.dto;

import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class SeatRecommendationDto {
	private List<Long> seatIds;
	private List<String> seatNumbers;
	private String rowName;
	private int score;
	private double totalPrice;
	private String categorySummary;
	private String reason;
}
