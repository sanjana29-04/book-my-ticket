package com.jsp.book.dto;

import com.jsp.book.entity.Show;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ShowSummaryDto {
	private Show show;
	private int totalSeats;
	private int availableSeats;
	private int occupancyPercent;
	private String vibeLabel;
	private String vibeBadgeClass;
	private long standardAvailable;
	private long premiumAvailable;
	private long vipAvailable;
	private double minPrice;
}
