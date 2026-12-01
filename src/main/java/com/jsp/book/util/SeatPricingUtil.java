package com.jsp.book.util;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.jsp.book.entity.ShowSeat;

public final class SeatPricingUtil {

	private static final Pattern YT_PATTERN = Pattern
			.compile("(?:youtube\\.com/(?:watch\\?(?:.*&)?v=|embed/|shorts/)|youtu\\.be/)([A-Za-z0-9_-]{11})");

	private SeatPricingUtil() {
	}

	/**
	 * Computes the seat price using its category multiplier relative to the show's base ticket price.
	 */
	public static double calculateSeatPrice(double basePrice, String category) {
		if (category == null) {
			return Math.round(basePrice);
		}
		return switch (category.toUpperCase()) {
		case "VIP" -> Math.round(basePrice * 1.6);
		case "PREMIUM" -> Math.round(basePrice * 1.3);
		default -> Math.round(basePrice);
		};
	}

	/**
	 * Sums total price for a collection of show seats.
	 */
	public static double calculateSeatsTotal(double basePrice, List<ShowSeat> seats) {
		return seats.stream().mapToDouble(s -> calculateSeatPrice(basePrice, s.getSeat().getCategory())).sum();
	}

	/**
	 * Builds a concise breakdown string like "2×STANDARD, 1×VIP".
	 */
	public static String summarizeCategories(List<ShowSeat> seats) {
		Map<String, Long> counts = seats.stream()
				.collect(Collectors.groupingBy(s -> s.getSeat().getCategory(), Collectors.counting()));
		return counts.entrySet().stream()
				.map(e -> e.getValue() + "×" + e.getKey())
				.collect(Collectors.joining(", "));
	}

	/**
	 * Calculates discount amount for built-in promo codes.
	 */
	public static double calculatePromoDiscount(String promoCode, double subtotal) {
		if (promoCode == null || promoCode.isBlank() || subtotal <= 0) {
			return 0.0;
		}
		String code = promoCode.trim().toUpperCase();
		return switch (code) {
		case "FIRST20" -> Math.min(Math.round(subtotal * 0.20), 150.0);
		case "WEEKEND15" -> Math.min(Math.round(subtotal * 0.15), 120.0);
		case "BMT100" -> subtotal >= 400.0 ? 100.0 : 0.0;
		default -> 0.0;
		};
	}

	/**
	 * Normalizes a YouTube URL to an embeddable URL, or returns null if unrecognized.
	 */
	public static String toYoutubeEmbedUrl(String trailerLink) {
		if (trailerLink == null || trailerLink.isBlank()) {
			return null;
		}
		Matcher matcher = YT_PATTERN.matcher(trailerLink);
		if (matcher.find()) {
			return "https://www.youtube.com/embed/" + matcher.group(1);
		}
		return null;
	}
}
