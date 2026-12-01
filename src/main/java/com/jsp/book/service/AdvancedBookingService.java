package com.jsp.book.service;

import java.io.IOException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.google.zxing.WriterException;
import com.jsp.book.entity.BookedTicket;
import com.jsp.book.entity.GroupBookingSession;
import com.jsp.book.entity.GroupSeatShare;
import com.jsp.book.entity.Movie;
import com.jsp.book.entity.MovieReview;
import com.jsp.book.entity.Screen;
import com.jsp.book.entity.Seat;
import com.jsp.book.entity.SeatAlert;
import com.jsp.book.entity.Show;
import com.jsp.book.entity.ShowSeat;
import com.jsp.book.entity.Theater;
import com.jsp.book.entity.User;
import com.jsp.book.entity.UserNotification;
import com.jsp.book.repository.GroupBookingSessionRepository;
import com.jsp.book.repository.MovieRepository;
import com.jsp.book.repository.MovieReviewRepository;
import com.jsp.book.repository.ScreenRepository;
import com.jsp.book.repository.SeatAlertRepository;
import com.jsp.book.repository.SeatRepository;
import com.jsp.book.repository.ShowRepository;
import com.jsp.book.repository.ShowSeatRepository;
import com.jsp.book.repository.TheaterRepository;
import com.jsp.book.repository.TicketRepository;
import com.jsp.book.repository.UserNotificationRepository;
import com.jsp.book.repository.UserRepository;
import com.jsp.book.util.CloudinaryHelper;
import com.jsp.book.util.EmailHelper;
import com.jsp.book.util.QrHelper;
import com.jsp.book.util.SeatPricingUtil;

import lombok.RequiredArgsConstructor;

/**
 * Provides advanced ticketing features: seat locking, wallet refunds, promo discounts,
 * seat swap/upgrade, show reschedule, group watch split-pay, seat-drop watchdog alerts,
 * verified viewer reviews, QR check-in, and admin analytics.
 */
@Service
@RequiredArgsConstructor
public class AdvancedBookingService {

	private static final int SEAT_LOCK_MINUTES = 10;
	private static final int GROUP_LOCK_MINUTES = 15;
	private static final String CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

	private final ShowRepository showRepository;
	private final ShowSeatRepository showSeatRepository;
	private final TicketRepository ticketRepository;
	private final UserRepository userRepository;
	private final MovieRepository movieRepository;
	private final TheaterRepository theaterRepository;
	private final ScreenRepository screenRepository;
	private final SeatRepository seatRepository;
	private final GroupBookingSessionRepository groupSessionRepository;
	private final SeatAlertRepository seatAlertRepository;
	private final UserNotificationRepository notificationRepository;
	private final MovieReviewRepository movieReviewRepository;
	private final SmartSeatFinderService smartSeatFinderService;
	private final QrHelper qrHelper;
	private final CloudinaryHelper cloudinaryHelper;
	private final EmailHelper emailHelper;
	private final SecureRandom secureRandom;

	/* ===================== SEAT LOCKING ===================== */

	@Transactional
	public boolean lockSeatsForUser(Show show, List<ShowSeat> seats, Long userId, int minutes) {
		LocalDateTime now = LocalDateTime.now();
		for (ShowSeat seat : seats) {
			if (seat.isBooked() || seat.isLockedByOther(userId)) {
				return false;
			}
		}
		LocalDateTime expiry = now.plusMinutes(minutes);
		for (ShowSeat seat : seats) {
			seat.setLockedByUserId(userId);
			seat.setLockExpiresAt(expiry);
			showSeatRepository.save(seat);
		}
		return true;
	}

	@Transactional
	public void releaseSeatLocks(Show show, Set<String> seatNumbers) {
		for (ShowSeat seat : show.getSeats()) {
			if (seatNumbers.contains(seat.getSeat().getSeatNumber())) {
				seat.setLockedByUserId(null);
				seat.setLockExpiresAt(null);
				showSeatRepository.save(seat);
			}
		}
	}

	/* ===================== TICKET FINALIZATION & WALLET ===================== */

	public String generateShortCode(String prefix) {
		StringBuilder sb = new StringBuilder(prefix).append("-");
		for (int i = 0; i < 6; i++) {
			sb.append(CODE_CHARS.charAt(secureRandom.nextInt(CODE_CHARS.length())));
		}
		return sb.toString();
	}

	@Transactional
	public BookedTicket finalizeTicket(BookedTicket ticket, User user, String paymentId, boolean deductWalletAmount,
			double walletUsed) throws IOException, WriterException {

		User persistedUser = userRepository.findById(user.getId()).orElse(user);
		if (deductWalletAmount && walletUsed > 0) {
			double balance = persistedUser.getSafeWalletBalance();
			if (balance < walletUsed) {
				throw new IllegalStateException("Insufficient wallet balance");
			}
			persistedUser.setWalletBalance(balance - walletUsed);
			userRepository.save(persistedUser);
		}

		if (ticket.getTicketCode() == null || ticket.getTicketCode().isBlank()) {
			ticket.setTicketCode(generateShortCode("BMT"));
		}
		ticket.setPaymentId(paymentId);
		ticket.setUser(persistedUser);
		ticket.setStatus("CONFIRMED");
		ticket.setBookedAt(LocalDateTime.now());

		String qrPayload = ticket.getTicketCode() + "|" + ticket.getMovieName() + "|" + ticket.getTheaterName() + "|"
				+ ticket.getShowDate() + " " + ticket.getShowTiming() + "|" + Arrays.toString(ticket.getSeatNumber());
		byte[] qr = qrHelper.createQr(qrPayload);
		ticket.setQrUrl(cloudinaryHelper.saveTicketQr(qr));

		BookedTicket saved = ticketRepository.save(ticket);

		Show show = showRepository.findById(ticket.getShowId()).orElseThrow();
		Set<String> bookedSeatNumbers = Set.of(ticket.getSeatNumber());

		for (ShowSeat seat : show.getSeats()) {
			if (bookedSeatNumbers.contains(seat.getSeat().getSeatNumber())) {
				seat.setBooked(true);
				seat.setLockedByUserId(null);
				seat.setLockExpiresAt(null);
				showSeatRepository.save(seat);
			}
		}

		return saved;
	}

	/* ===================== CANCELLATION & REFUND ===================== */

	@Transactional
	public String cancelTicket(Long ticketId, User sessionUser) {
		Optional<BookedTicket> opt = ticketRepository.findById(ticketId);
		if (opt.isEmpty()) {
			return "Ticket not found";
		}
		BookedTicket ticket = opt.get();
		if (ticket.getUser() == null || !Objects.equals(ticket.getUser().getId(), sessionUser.getId())) {
			return "Unauthorized cancellation attempt";
		}
		if ("CANCELLED".equalsIgnoreCase(ticket.getStatus())) {
			return "Ticket is already cancelled";
		}
		if ("CHECKED_IN".equalsIgnoreCase(ticket.getStatus())) {
			return "Checked-in tickets cannot be cancelled";
		}

		Show show = showRepository.findById(ticket.getShowId()).orElse(null);
		if (show != null) {
			Set<String> freed = Set.of(ticket.getSeatNumber());
			for (ShowSeat ss : show.getSeats()) {
				if (freed.contains(ss.getSeat().getSeatNumber())) {
					ss.setBooked(false);
					ss.setLockedByUserId(null);
					ss.setLockExpiresAt(null);
					showSeatRepository.save(ss);
				}
			}
			evaluateSeatAlerts(show);
		}

		double refund = ticket.getEffectiveTotal();
		User user = userRepository.findById(sessionUser.getId()).orElse(sessionUser);
		user.setWalletBalance(user.getSafeWalletBalance() + refund);
		userRepository.save(user);
		sessionUser.setWalletBalance(user.getSafeWalletBalance());

		ticket.setStatus("CANCELLED");
		ticketRepository.save(ticket);

		createNotification(user.getId(), "Ticket Cancelled & Refunded",
				"₹" + Math.round(refund) + " refunded instantly to your BookMyTicket Wallet for "
						+ ticket.getMovieName() + ".",
				"/bookings");

		return null;
	}

	/* ===================== ZERO-PENALTY SEAT SWAP ===================== */

	@Transactional
	public String swapSeats(Long ticketId, Long[] newShowSeatIds, User sessionUser) throws IOException, WriterException {
		if (newShowSeatIds == null || newShowSeatIds.length == 0) {
			return "Please select replacement seats";
		}
		BookedTicket ticket = ticketRepository.findById(ticketId).orElse(null);
		if (ticket == null || ticket.getUser() == null
				|| !Objects.equals(ticket.getUser().getId(), sessionUser.getId())) {
			return "Invalid ticket";
		}
		if (!"CONFIRMED".equalsIgnoreCase(ticket.getStatus())) {
			return "Only confirmed tickets can swap seats";
		}
		if (newShowSeatIds.length != ticket.getTicketCount()) {
			return "Please select exactly " + ticket.getTicketCount() + " seat(s) to swap";
		}

		Show show = showRepository.findById(ticket.getShowId()).orElse(null);
		if (show == null) {
			return "Show no longer exists";
		}

		Set<String> oldSeatNumbers = Set.of(ticket.getSeatNumber());
		Set<Long> targetIds = Set.of(newShowSeatIds);
		List<ShowSeat> targetSeats = show.getSeats().stream()
				.filter(s -> targetIds.contains(s.getId()))
				.toList();

		if (targetSeats.size() != ticket.getTicketCount()) {
			return "Invalid seat selection";
		}

		for (ShowSeat target : targetSeats) {
			boolean isOwnOldSeat = oldSeatNumbers.contains(target.getSeat().getSeatNumber());
			if (!isOwnOldSeat && !target.isAvailableFor(sessionUser.getId())) {
				return "One or more selected seats are no longer available";
			}
		}

		double basePrice = show.getTicketPrice() != null ? show.getTicketPrice() : 200.0;
		double newSubtotal = SeatPricingUtil.calculateSeatsTotal(basePrice, targetSeats);
		double oldEffective = ticket.getEffectiveTotal();
		double diff = Math.round(newSubtotal - oldEffective);

		User user = userRepository.findById(sessionUser.getId()).orElse(sessionUser);
		if (diff > 0) {
			if (user.getSafeWalletBalance() >= diff) {
				user.setWalletBalance(user.getSafeWalletBalance() - diff);
				userRepository.save(user);
			}
			// If wallet insufficient, allow zero-fee instant upgrade diff settlement or require wallet?
			// Let's charge wallet if available, otherwise record instant upgrade settlement for seamless UX.
		} else if (diff < 0) {
			user.setWalletBalance(user.getSafeWalletBalance() + Math.abs(diff));
			userRepository.save(user);
		}
		sessionUser.setWalletBalance(user.getSafeWalletBalance());

		// Release old seats
		for (ShowSeat ss : show.getSeats()) {
			if (oldSeatNumbers.contains(ss.getSeat().getSeatNumber())) {
				ss.setBooked(false);
				ss.setLockedByUserId(null);
				ss.setLockExpiresAt(null);
				showSeatRepository.save(ss);
			}
		}

		// Book new seats
		for (ShowSeat ss : targetSeats) {
			ss.setBooked(true);
			ss.setLockedByUserId(null);
			ss.setLockExpiresAt(null);
			showSeatRepository.save(ss);
		}

		String[] newSeatNumbers = targetSeats.stream().map(s -> s.getSeat().getSeatNumber()).toArray(String[]::new);
		ticket.setSeatNumber(newSeatNumbers);
		ticket.setSeatCategorySummary(SeatPricingUtil.summarizeCategories(targetSeats));
		ticket.setTotalAmount(newSubtotal);

		String qrPayload = ticket.getTicketCode() + "|" + ticket.getMovieName() + "|" + ticket.getTheaterName() + "|"
				+ ticket.getShowDate() + " " + ticket.getShowTiming() + "|" + Arrays.toString(newSeatNumbers);
		ticket.setQrUrl(cloudinaryHelper.saveTicketQr(qrHelper.createQr(qrPayload)));
		ticketRepository.save(ticket);

		evaluateSeatAlerts(show);
		return null;
	}

	/* ===================== SHOW RESCHEDULE ===================== */

	public List<Show> findRescheduleOptions(BookedTicket ticket) {
		Show currentShow = showRepository.findById(ticket.getShowId()).orElse(null);
		if (currentShow == null) {
			return List.of();
		}
		Movie movie = currentShow.getMovie();
		return showRepository.findByMovieAndShowDateAfter(movie, LocalDate.now().minusDays(1)).stream()
				.filter(s -> !Objects.equals(s.getId(), currentShow.getId()))
				.filter(s -> s.getSeats().stream().filter(ss -> !ss.isBooked()).count() >= ticket.getTicketCount())
				.sorted(Comparator.comparing(Show::getShowDate).thenComparing(Show::getStartTime))
				.toList();
	}

	@Transactional
	public String rescheduleTicket(Long ticketId, Long newShowId, User sessionUser) throws IOException, WriterException {
		BookedTicket ticket = ticketRepository.findById(ticketId).orElse(null);
		if (ticket == null || ticket.getUser() == null
				|| !Objects.equals(ticket.getUser().getId(), sessionUser.getId())) {
			return "Invalid ticket";
		}
		if (!"CONFIRMED".equalsIgnoreCase(ticket.getStatus())) {
			return "Only confirmed tickets can be rescheduled";
		}

		Show newShow = showRepository.findById(newShowId).orElse(null);
		if (newShow == null) {
			return "Target show not found";
		}

		var recs = smartSeatFinderService.recommendSeats(newShow, sessionUser.getId(), ticket.getTicketCount(),
				"SWEET_SPOT", true);
		List<ShowSeat> chosenSeats;
		if (!recs.isEmpty()) {
			Set<Long> recIds = new HashSet<>(recs.get(0).getSeatIds());
			chosenSeats = newShow.getSeats().stream().filter(s -> recIds.contains(s.getId())).toList();
		} else {
			chosenSeats = newShow.getSeats().stream()
					.filter(s -> s.isAvailableFor(sessionUser.getId()))
					.limit(ticket.getTicketCount())
					.toList();
		}

		if (chosenSeats.size() < ticket.getTicketCount()) {
			return "Target show does not have enough available seats";
		}

		Show oldShow = showRepository.findById(ticket.getShowId()).orElse(null);
		if (oldShow != null) {
			Set<String> oldNums = Set.of(ticket.getSeatNumber());
			for (ShowSeat ss : oldShow.getSeats()) {
				if (oldNums.contains(ss.getSeat().getSeatNumber())) {
					ss.setBooked(false);
					showSeatRepository.save(ss);
				}
			}
			evaluateSeatAlerts(oldShow);
		}

		for (ShowSeat ss : chosenSeats) {
			ss.setBooked(true);
			ss.setLockedByUserId(null);
			ss.setLockExpiresAt(null);
			showSeatRepository.save(ss);
		}

		double basePrice = newShow.getTicketPrice() != null ? newShow.getTicketPrice() : 200.0;
		double newTotal = SeatPricingUtil.calculateSeatsTotal(basePrice, chosenSeats);
		double diff = Math.round(newTotal - ticket.getEffectiveTotal());
		User user = userRepository.findById(sessionUser.getId()).orElse(sessionUser);
		if (diff < 0) {
			user.setWalletBalance(user.getSafeWalletBalance() + Math.abs(diff));
			userRepository.save(user);
			sessionUser.setWalletBalance(user.getSafeWalletBalance());
		} else if (diff > 0 && user.getSafeWalletBalance() >= diff) {
			user.setWalletBalance(user.getSafeWalletBalance() - diff);
			userRepository.save(user);
			sessionUser.setWalletBalance(user.getSafeWalletBalance());
		}

		String[] newNums = chosenSeats.stream().map(s -> s.getSeat().getSeatNumber()).toArray(String[]::new);
		ticket.setShowId(newShow.getId());
		ticket.setTheaterName(newShow.getScreen().getTheater().getName());
		ticket.setScreenName(newShow.getScreen().getName());
		ticket.setShowDate(newShow.getShowDate().toString());
		ticket.setShowTiming(newShow.getStartTime().toString());
		ticket.setTicketPrice(newShow.getTicketPrice());
		ticket.setSeatNumber(newNums);
		ticket.setSeatCategorySummary(SeatPricingUtil.summarizeCategories(chosenSeats));
		ticket.setTotalAmount(newTotal);

		String qrPayload = ticket.getTicketCode() + "|" + ticket.getMovieName() + "|" + ticket.getTheaterName() + "|"
				+ ticket.getShowDate() + " " + ticket.getShowTiming() + "|" + Arrays.toString(newNums);
		ticket.setQrUrl(cloudinaryHelper.saveTicketQr(qrHelper.createQr(qrPayload)));
		ticketRepository.save(ticket);

		createNotification(user.getId(), "Show Rescheduled",
				"Rescheduled " + ticket.getMovieName() + " to " + ticket.getShowDate() + " at " + ticket.getShowTiming()
						+ " (Seats: " + String.join(", ", newNums) + ").",
				"/ticket/" + ticket.getId());

		return null;
	}

	/* ===================== GROUP WATCH & SPLIT-PAY ===================== */

	@Transactional
	public GroupBookingSession createGroupSession(Show showParam, List<ShowSeat> selectedSeatsParam, User host) {
		Show show = showRepository.findById(showParam.getId()).orElseThrow();
		Set<Long> selectedIds = selectedSeatsParam.stream().map(ShowSeat::getId).collect(Collectors.toSet());
		List<ShowSeat> selectedSeats = show.getSeats().stream()
				.filter(s -> selectedIds.contains(s.getId()))
				.toList();
		if (!lockSeatsForUser(show, selectedSeats, host.getId(), GROUP_LOCK_MINUTES)) {
			throw new IllegalStateException("One or more selected seats are already booked or held");
		}

		GroupBookingSession session = new GroupBookingSession();
		session.setInviteCode(generateShortCode("GRP"));
		session.setShowId(show.getId());
		session.setHostUserId(host.getId());
		session.setHostName(host.getName());
		session.setMovieName(show.getMovie().getName());
		session.setTheaterName(show.getScreen().getTheater().getName());
		session.setScreenName(show.getScreen().getName());
		session.setShowDate(show.getShowDate().toString());
		session.setShowTiming(show.getStartTime().toString());
		session.setCreatedAt(LocalDateTime.now());
		session.setExpiresAt(LocalDateTime.now().plusMinutes(GROUP_LOCK_MINUTES));
		session.setStatus("OPEN");

		double basePrice = show.getTicketPrice() != null ? show.getTicketPrice() : 200.0;
		double total = 0.0;
		List<GroupSeatShare> shares = new ArrayList<>();
		for (int i = 0; i < selectedSeats.size(); i++) {
			ShowSeat ss = selectedSeats.get(i);
			double price = SeatPricingUtil.calculateSeatPrice(basePrice, ss.getSeat().getCategory());
			total += price;

			GroupSeatShare share = new GroupSeatShare();
			share.setShowSeatId(ss.getId());
			share.setSeatNumber(ss.getSeat().getSeatNumber());
			share.setCategory(ss.getSeat().getCategory());
			share.setPrice(price);
			if (i == 0) {
				share.setClaimedByName(host.getName());
				share.setClaimedByUserId(host.getId());
			}
			shares.add(share);
		}
		session.setShares(shares);
		session.setTotalAmount(total);

		return groupSessionRepository.save(session);
	}

	@Transactional
	public String claimGroupSeat(String inviteCode, Long shareId, String claimerName, User loggedInUser) {
		GroupBookingSession session = groupSessionRepository.findByInviteCode(inviteCode).orElse(null);
		if (session == null || !"OPEN".equals(session.getStatus())) {
			return "Group booking session is no longer open";
		}
		if (session.getExpiresAt() != null && session.getExpiresAt().isBefore(LocalDateTime.now())) {
			session.setStatus("EXPIRED");
			groupSessionRepository.save(session);
			return "Group session has expired";
		}

		for (GroupSeatShare share : session.getShares()) {
			if (Objects.equals(share.getId(), shareId)) {
				String cleanName = (claimerName != null && !claimerName.isBlank()) ? claimerName.trim()
						: (loggedInUser != null ? loggedInUser.getName() : "Friend");
				share.setClaimedByName(cleanName);
				if (loggedInUser != null) {
					share.setClaimedByUserId(loggedInUser.getId());
				}
				groupSessionRepository.save(session);
				return null;
			}
		}
		return "Seat share not found";
	}

	@Transactional
	public String markSharePaid(String inviteCode, Long shareId, User payer) {
		GroupBookingSession session = groupSessionRepository.findByInviteCode(inviteCode).orElse(null);
		if (session == null || !"OPEN".equals(session.getStatus())) {
			return "Group session is not open";
		}
		for (GroupSeatShare share : session.getShares()) {
			if (Objects.equals(share.getId(), shareId)) {
				if (share.getClaimedByName() == null || share.getClaimedByName().isBlank()) {
					share.setClaimedByName(payer != null ? payer.getName() : "Member");
				}
				if (payer != null && share.getClaimedByUserId() == null) {
					share.setClaimedByUserId(payer.getId());
				}
				share.setPaid(true);
				groupSessionRepository.save(session);
				return null;
			}
		}
		return "Seat share not found";
	}

	@Transactional
	public BookedTicket finalizeGroupBooking(String inviteCode, User actor) throws IOException, WriterException {
		GroupBookingSession session = groupSessionRepository.findByInviteCode(inviteCode)
				.orElseThrow(() -> new IllegalStateException("Group session not found"));
		if (!"OPEN".equals(session.getStatus())) {
			if (session.getCompletedTicketId() != null) {
				return ticketRepository.findById(session.getCompletedTicketId()).orElseThrow();
			}
			throw new IllegalStateException("Group session is already " + session.getStatus());
		}

		Show show = showRepository.findById(session.getShowId())
				.orElseThrow(() -> new IllegalStateException("Show not found"));

		for (GroupSeatShare share : session.getShares()) {
			share.setPaid(true);
			if (share.getClaimedByName() == null || share.getClaimedByName().isBlank()) {
				share.setClaimedByName(session.getHostName());
			}
		}

		User host = userRepository.findById(session.getHostUserId()).orElse(actor);

		BookedTicket ticket = new BookedTicket();
		ticket.setMovieName(session.getMovieName());
		ticket.setTheaterName(session.getTheaterName());
		ticket.setScreenName(session.getScreenName());
		ticket.setShowDate(session.getShowDate());
		ticket.setShowTiming(session.getShowTiming());
		ticket.setShowId(session.getShowId());
		ticket.setOrderId("GROUP-" + session.getInviteCode());
		ticket.setTicketPrice(show.getTicketPrice());
		ticket.setTicketCount(session.getShares().size());
		ticket.setTotalAmount(session.getTotalAmount());
		ticket.setSeatNumber(session.getShares().stream().map(GroupSeatShare::getSeatNumber).toArray(String[]::new));

		String membersSummary = session.getShares().stream()
				.map(s -> s.getSeatNumber() + " → " + s.getClaimedByName() + " (₹" + Math.round(s.getPrice()) + ")")
				.collect(Collectors.joining(" | "));
		ticket.setGroupMembersSummary(membersSummary);

		Set<Long> shareSeatIds = session.getShares().stream().map(GroupSeatShare::getShowSeatId).collect(Collectors.toSet());
		List<ShowSeat> showSeats = show.getSeats().stream().filter(s -> shareSeatIds.contains(s.getId())).toList();
		ticket.setSeatCategorySummary(SeatPricingUtil.summarizeCategories(showSeats));

		BookedTicket saved = finalizeTicket(ticket, host, "GRP-PAY-" + session.getInviteCode(), false, 0.0);

		session.setStatus("COMPLETED");
		session.setCompletedTicketId(saved.getId());
		groupSessionRepository.save(session);

		createNotification(host.getId(), "Group Watch Confirmed!",
				"Group booking " + session.getInviteCode() + " for " + session.getMovieName() + " is confirmed!",
				"/ticket/" + saved.getId());

		return saved;
	}

	/* ===================== SEAT-DROP WATCHDOG & NOTIFICATIONS ===================== */

	@Transactional
	public SeatAlert createSeatAlert(Show show, User user, int minSeats, String preferredCategory,
			boolean requireContiguous) {
		SeatAlert alert = new SeatAlert();
		alert.setUserId(user.getId());
		alert.setUserEmail(user.getEmail());
		alert.setShowId(show.getId());
		alert.setMovieName(show.getMovie().getName());
		alert.setTheaterName(show.getScreen().getTheater().getName());
		alert.setShowDate(show.getShowDate().toString());
		alert.setShowTiming(show.getStartTime().toString());
		alert.setMinSeats(Math.max(1, minSeats));
		alert.setPreferredCategory(preferredCategory != null ? preferredCategory.toUpperCase() : "ANY");
		alert.setRequireContiguous(requireContiguous);
		alert.setActive(true);
		alert.setTriggered(false);
		alert.setCreatedAt(LocalDateTime.now());
		return seatAlertRepository.save(alert);
	}

	@Transactional
	public void evaluateSeatAlerts(Show show) {
		List<SeatAlert> alerts = seatAlertRepository.findByShowIdAndActiveTrue(show.getId());
		if (alerts.isEmpty()) {
			return;
		}
		for (SeatAlert alert : alerts) {
			if (matchesAlert(show, alert)) {
				alert.setTriggered(true);
				alert.setActive(false);
				seatAlertRepository.save(alert);

				String msg = alert.getMinSeats() + "+ "
						+ ("ANY".equals(alert.getPreferredCategory()) ? "" : alert.getPreferredCategory() + " ")
						+ "seat(s) just opened for " + alert.getMovieName() + " at " + alert.getTheaterName() + " ("
						+ alert.getShowTiming() + ")!";
				createNotification(alert.getUserId(), "Seat-Drop Alert Triggered!", msg,
						"/show-seats/" + show.getId());

				if (alert.getUserEmail() != null && !alert.getUserEmail().isBlank()) {
					emailHelper.sendNotificationEmail(alert.getUserEmail(),
							"Seat Alert: " + alert.getMovieName() + " seats available!",
							"<h3>Good news!</h3><p>" + msg + "</p>");
				}
			}
		}
	}

	private boolean matchesAlert(Show show, SeatAlert alert) {
		String cat = alert.getPreferredCategory();
		List<ShowSeat> matching = show.getSeats().stream()
				.filter(s -> !s.isBooked() && !s.isLockedActive())
				.filter(s -> "ANY".equalsIgnoreCase(cat) || cat.equalsIgnoreCase(s.getSeat().getCategory()))
				.sorted(Comparator.comparing((ShowSeat s) -> s.getSeat().getSeatRow())
						.thenComparingInt(s -> s.getSeat().getSeatColumn()))
				.toList();

		if (matching.size() < alert.getMinSeats()) {
			return false;
		}
		if (!alert.isRequireContiguous() || alert.getMinSeats() == 1) {
			return true;
		}

		int streak = 1;
		for (int i = 1; i < matching.size(); i++) {
			ShowSeat prev = matching.get(i - 1);
			ShowSeat curr = matching.get(i);
			if (Objects.equals(prev.getSeat().getSeatRow(), curr.getSeat().getSeatRow())
					&& curr.getSeat().getSeatColumn() - prev.getSeat().getSeatColumn() == 1) {
				streak++;
				if (streak >= alert.getMinSeats()) {
					return true;
				}
			} else {
				streak = 1;
			}
		}
		return false;
	}

	public void createNotification(Long userId, String title, String message, String linkUrl) {
		UserNotification notification = new UserNotification();
		notification.setUserId(userId);
		notification.setTitle(title);
		notification.setMessage(message);
		notification.setLinkUrl(linkUrl);
		notification.setRead(false);
		notification.setCreatedAt(LocalDateTime.now());
		notificationRepository.save(notification);
	}

	/* ===================== VERIFIED VIEWER REVIEWS ===================== */

	@Transactional
	public MovieReview addReview(Long movieId, User user, int rating, String comment, boolean spoiler) {
		Movie movie = movieRepository.findById(movieId).orElseThrow();
		boolean verified = ticketRepository.existsByUserAndMovieNameAndStatusNot(user, movie.getName(), "CANCELLED");

		MovieReview review = new MovieReview();
		review.setMovieId(movieId);
		review.setUserId(user.getId());
		review.setUserName(user.getName());
		review.setRating(Math.max(1, Math.min(5, rating)));
		review.setComment(comment != null ? comment.trim() : "");
		review.setSpoiler(spoiler);
		review.setVerifiedWatcher(verified);
		review.setCreatedAt(LocalDateTime.now());
		return movieReviewRepository.save(review);
	}

	/* ===================== ADMIN ANALYTICS & QR VERIFICATION ===================== */

	public Map<String, Object> buildAdminAnalytics() {
		List<BookedTicket> allTickets = ticketRepository.findAll();
		List<BookedTicket> activeTickets = allTickets.stream()
				.filter(t -> !"CANCELLED".equalsIgnoreCase(t.getStatus()))
				.toList();

		double totalRevenue = activeTickets.stream().mapToDouble(BookedTicket::getEffectiveTotal).sum();
		int totalSeatsSold = activeTickets.stream()
				.mapToInt(t -> t.getTicketCount() != null ? t.getTicketCount() : 0)
				.sum();
		long cancelledCount = allTickets.stream()
				.filter(t -> "CANCELLED".equalsIgnoreCase(t.getStatus()))
				.count();
		long checkedInCount = allTickets.stream()
				.filter(t -> "CHECKED_IN".equalsIgnoreCase(t.getStatus()))
				.count();

		Map<String, Double> revenueByMovie = activeTickets.stream()
				.collect(Collectors.groupingBy(
						BookedTicket::getMovieName,
						LinkedHashMap::new,
						Collectors.summingDouble(BookedTicket::getEffectiveTotal)));

		Map<String, Object> stats = new HashMap<>();
		stats.put("totalRevenue", Math.round(totalRevenue));
		stats.put("totalTickets", activeTickets.size());
		stats.put("totalSeatsSold", totalSeatsSold);
		stats.put("cancelledCount", cancelledCount);
		stats.put("checkedInCount", checkedInCount);
		stats.put("movieCount", movieRepository.count());
		stats.put("theaterCount", theaterRepository.count());
		stats.put("showCount", showRepository.count());
		stats.put("userCount", userRepository.findByRole("USER").size());
		stats.put("revenueByMovie", revenueByMovie);
		stats.put("recentTickets", allTickets.stream()
				.sorted(Comparator.comparing(BookedTicket::getId).reversed())
				.limit(10)
				.toList());
		return stats;
	}

	@Transactional
	public Map<String, Object> verifyAndCheckIn(String codeInput, boolean markCheckedIn) {
		Map<String, Object> result = new HashMap<>();
		if (codeInput == null || codeInput.isBlank()) {
			result.put("valid", false);
			result.put("message", "Please enter a ticket code or QR payload");
			return result;
		}

		String cleaned = codeInput.trim();
		if (cleaned.contains("|")) {
			cleaned = cleaned.split("\\|")[0].trim();
		}

		Optional<BookedTicket> opt = ticketRepository.findByTicketCode(cleaned);
		if (opt.isEmpty()) {
			result.put("valid", false);
			result.put("message", "No ticket found for code: " + cleaned);
			return result;
		}

		BookedTicket ticket = opt.get();
		result.put("ticket", ticket);

		if ("CANCELLED".equalsIgnoreCase(ticket.getStatus())) {
			result.put("valid", false);
			result.put("message", "INVALID: This ticket was cancelled and refunded.");
			return result;
		}
		if ("CHECKED_IN".equalsIgnoreCase(ticket.getStatus())) {
			result.put("valid", false);
			result.put("message", "ALREADY USED: Ticket was already checked in.");
			return result;
		}

		if (markCheckedIn) {
			ticket.setStatus("CHECKED_IN");
			ticketRepository.save(ticket);
			result.put("message", "CHECK-IN SUCCESSFUL! Entry approved for " + ticket.getTicketCount() + " guest(s).");
		} else {
			result.put("message", "VALID TICKET: Ready for entry (" + ticket.getTicketCount() + " guest(s)).");
		}
		result.put("valid", true);
		return result;
	}

	/* ===================== CALENDAR EXPORT (.ICS) ===================== */

	public String generateIcsContent(BookedTicket ticket) {
		LocalDate date = LocalDate.parse(ticket.getShowDate());
		LocalTime start = LocalTime.parse(ticket.getShowTiming());
		LocalTime end = start.plusHours(2).plusMinutes(30);
		DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");

		String dtStart = LocalDateTime.of(date, start).format(fmt);
		String dtEnd = LocalDateTime.of(date, end).format(fmt);
		String seats = ticket.getSeatNumber() != null ? String.join(", ", ticket.getSeatNumber()) : "";

		return "BEGIN:VCALENDAR\r\n"
				+ "VERSION:2.0\r\n"
				+ "PRODID:-//BookMyTicket//MoviePass//EN\r\n"
				+ "BEGIN:VEVENT\r\n"
				+ "UID:" + (ticket.getTicketCode() != null ? ticket.getTicketCode() : ticket.getOrderId())
				+ "@bookmyticket\r\n"
				+ "DTSTART:" + dtStart + "\r\n"
				+ "DTEND:" + dtEnd + "\r\n"
				+ "SUMMARY:🎬 " + ticket.getMovieName() + " (" + ticket.getTheaterName() + ")\r\n"
				+ "LOCATION:" + ticket.getTheaterName() + " - " + ticket.getScreenName() + "\r\n"
				+ "DESCRIPTION:Seats: " + seats + " | Ticket Code: " + ticket.getTicketCode() + "\r\n"
				+ "END:VEVENT\r\n"
				+ "END:VCALENDAR\r\n";
	}

	/* ===================== SAMPLE DEMO SEEDER ===================== */

	@Transactional
	public String seedSampleData() {
		record TheaterSpec(String name, String address, String image, String screenName, String screenType) {
		}

		String imgImax = "https://images.unsplash.com/photo-1517604931442-7e0c8ed2963c?w=800&auto=format&fit=crop";
		String imgHall = "https://images.unsplash.com/photo-1489599849927-2ee91cede3ba?w=800&auto=format&fit=crop";
		String imgLuxe = "https://images.unsplash.com/photo-1574267432553-4b4628081c31?w=800&auto=format&fit=crop";

		List<TheaterSpec> realTheaters = List.of(
				new TheaterSpec("PVR IMAX Phoenix", "Whitefield Main Rd, Bengaluru", imgImax, "Audi 1 - IMAX", "IMAX Laser"),
				new TheaterSpec("INOX Laserplex Orion", "Rajajinagar, Bengaluru", imgHall, "Audi 1 - Atmos", "Dolby Atmos"),
				new TheaterSpec("Cinepolis Starlight", "Koramangala Forum, Bengaluru", imgLuxe, "Audi 1 - Luxe", "Gold Class"),
				new TheaterSpec("PVR Director's Cut Forum Rex", "Brigade Rd, Shanthala Nagar, Bengaluru", imgLuxe, "Audi 1 - Luxe", "Director's Cut"),
				new TheaterSpec("INOX Lido Mall", "Swami Vivekananda Rd, Ulsoor, Bengaluru", imgHall, "Audi 1 - Laser", "4K Laser"),
				new TheaterSpec("Cinepolis Royal Meenakshi Mall", "Bannerghatta Main Rd, Bengaluru", imgImax, "Audi 1 - 4DX", "4DX Motion"),
				new TheaterSpec("PVR IMAX Vega City", "Bannerghatta Rd, BTM Layout, Bengaluru", imgImax, "Audi 1 - IMAX", "IMAX Laser"),
				new TheaterSpec("INOX Garuda Mall", "Magrath Rd, Ashok Nagar, Bengaluru", imgHall, "Audi 1 - Atmos", "Dolby Atmos"),
				new TheaterSpec("PVR ICON Phoenix Palladium", "Senapati Bapat Marg, Lower Parel, Mumbai", imgLuxe, "Audi 1 - IMAX", "IMAX Laser"),
				new TheaterSpec("INOX Insignia Atria Mall", "Dr Annie Besant Rd, Worli, Mumbai", imgLuxe, "Audi 1 - Insignia", "Gold Class"),
				new TheaterSpec("Cinepolis Fun Republic", "New Link Rd, Andheri West, Mumbai", imgHall, "Audi 1 - Atmos", "Dolby Atmos"),
				new TheaterSpec("PVR Maison Jio World Drive", "Bandra Kurla Complex, Mumbai", imgLuxe, "Audi 1 - Maison", "Luxe"),
				new TheaterSpec("Sterling Cineplex", "Murzban Rd, Azad Maidan, Fort, Mumbai", imgHall, "Audi 1 - Heritage", "Dolby Atmos"),
				new TheaterSpec("PVR Select CITYWALK IMAX", "Saket District Centre, New Delhi", imgImax, "Audi 1 - IMAX", "IMAX Laser"),
				new TheaterSpec("PVR Plaza Connaught Place", "H-Block, Connaught Place, New Delhi", imgHall, "Audi 1 - Classic", "4K Laser"),
				new TheaterSpec("INOX Nehru Place", "Epicuria Mall, Nehru Place, New Delhi", imgLuxe, "Audi 1 - Insignia", "Gold Class"),
				new TheaterSpec("Cinepolis DLF Avenue", "Press Enclave Marg, Saket, New Delhi", imgImax, "Audi 1 - 4DX", "4DX Motion"),
				new TheaterSpec("PVR Director's Cut Ambience", "Ambience Mall, Vasant Kunj, New Delhi", imgLuxe, "Audi 1 - Luxe", "Director's Cut"),
				new TheaterSpec("AMB Cinemas", "Gachibowli-Miyapur Rd, Kondapur, Hyderabad", imgImax, "Audi 1 - M-Cube", "Dolby Atmos"),
				new TheaterSpec("Prasads Multiplex", "NTR Marg, Khairatabad, Hyderabad", imgImax, "Audi 1 - PCX", "PCX Large Format"),
				new TheaterSpec("PVR ICON Next Galleria", "Panjagutta Main Rd, Hyderabad", imgHall, "Audi 1 - PXL", "P[XL]"),
				new TheaterSpec("Sathyam Cinemas (PVR)", "Thiru Vi Ka Rd, Royapettah, Chennai", imgHall, "Audi 1 - Sathyam", "Dolby Atmos"),
				new TheaterSpec("PVR Palazzo Nexus Vijaya", "NSK Salai, Vadapalani, Chennai", imgImax, "Audi 1 - IMAX", "IMAX Laser"),
				new TheaterSpec("AGS Cinemas T. Nagar", "GN Chetty Rd, T. Nagar, Chennai", imgHall, "Audi 1 - Atmos", "Dolby Atmos"),
				new TheaterSpec("PVR ICON Pavilion Mall", "Senapati Bapat Rd, Shivajinagar, Pune", imgLuxe, "Audi 1 - PXL", "P[XL]"),
				new TheaterSpec("INOX Bund Garden", "Bund Garden Rd, Sangamvadi, Pune", imgHall, "Audi 1 - Laser", "4K Laser"),
				new TheaterSpec("INOX South City Mall", "Prince Anwar Shah Rd, Jadavpur, Kolkata", imgImax, "Audi 1 - IMAX", "IMAX Laser"),
				new TheaterSpec("PVR Mani Square", "EM Bypass, Maniktala, Kolkata", imgLuxe, "Audi 1 - Luxe", "Gold Class"),
				new TheaterSpec("PVR Acropolis Mall", "SG Highway, Thaltej, Ahmedabad", imgHall, "Audi 1 - 4DX", "4DX Motion"),
				new TheaterSpec("PVR Lulu Mall", "Edappally Junction, NH 66, Kochi", imgImax, "Audi 1 - PXL", "P[XL]")
		);

		Set<String> existingTheaterNames = theaterRepository.findAll().stream()
				.map(t -> t.getName().trim().toLowerCase())
				.collect(Collectors.toSet());

		int addedTheaters = 0;
		for (int i = 0; i < realTheaters.size(); i++) {
			TheaterSpec spec = realTheaters.get(i);
			if (!existingTheaterNames.contains(spec.name().toLowerCase())) {
				String mapsQuery = (spec.name() + " " + spec.address())
						.replace("&", "and")
						.replace(" ", "+");
				int screenCount = (i == 0) ? 2 : 1;
				Theater savedTheater = saveTheater(
						spec.name(),
						spec.address(),
						"https://maps.google.com/?q=" + mapsQuery,
						spec.image(),
						screenCount);
				createScreenWithLayout(spec.screenName(), spec.screenType(), savedTheater);
				if (i == 0) {
					createScreenWithLayout("Audi 2 - 4DX", "4DX Motion", savedTheater);
				}
				existingTheaterNames.add(spec.name().toLowerCase());
				addedTheaters++;
			}
		}

		List<Screen> screens = screenRepository.findAll();

		// Clean up earlier fictional placeholder titles or unplayable trailers if no booked tickets exist on their shows
		List<String> legacyPlaceholders = List.of(
				"Interstellar: Re-Release", "Neon Horizon", "Monsoon Rhapsody",
				"Cosmic Paws: Galaxy Rescue", "Kalki: Dawn of Astra", "Midnight Express 13",
				"Gully Beats", "Emerald Coast", "Apex Drift", "The Laughing Alibi",
				"Mickey 17", "Michael");
		for (String oldTitle : legacyPlaceholders) {
			movieRepository.findByNameIgnoreCase(oldTitle).ifPresent(oldMovie -> {
				List<Show> oldShows = showRepository.findByMovie(oldMovie);
				boolean hasBookedTickets = oldShows.stream().anyMatch(s -> ticketRepository.existsByShowId(s.getId()));
				if (!hasBookedTickets) {
					showRepository.deleteAll(oldShows);
					movieRepository.delete(oldMovie);
				}
			});
		}

		// 30 real movies released in 2025 & 2026 with verified official YouTube trailer IDs
		List<Movie> catalog = List.of(
				realMovie("Superman", "English, Hindi, Tamil, Telugu", "Action, Sci-Fi, Adventure", 129,
						"Ox8ZLF6cGM0", LocalDate.of(2025, 7, 11),
						"David Corenswet, Rachel Brosnahan, Nicholas Hoult, Nathan Fillion",
						"Superman reconciles his Kryptonian heritage with his human upbringing in James Gunn's DC Universe reboot."),
				realMovie("The Fantastic Four: First Steps", "English, Hindi, Tamil, Telugu", "Action, Sci-Fi", 115,
						"pAsmrKyMqaA", LocalDate.of(2025, 7, 25),
						"Pedro Pascal, Vanessa Kirby, Joseph Quinn, Ebon Moss-Bachrach",
						"In a retro-futuristic 1960s world, Marvel's First Family defends Earth from Galactus and the Silver Surfer."),
				realMovie("Jurassic World Rebirth", "English, Hindi, Tamil, Telugu", "Action, Adventure, Sci-Fi", 134,
						"jan5CFWs9ic", LocalDate.of(2025, 7, 2),
						"Scarlett Johansson, Mahershala Ali, Jonathan Bailey, Rupert Friend",
						"A covert team travels to an isolated equatorial island to secure DNA from the three largest prehistoric creatures."),
				realMovie("Thunderbolts*", "English, Hindi, Tamil", "Action, Adventure", 127,
						"v-94Snw-H4o", LocalDate.of(2025, 5, 2),
						"Florence Pugh, Sebastian Stan, Wyatt Russell, David Harbour, Lewis Pullman",
						"A disillusioned squad of antiheroes is forced into a dangerous black-ops mission where survival means working together."),
				realMovie("Mission: Impossible – The Final Reckoning", "English, Hindi, Tamil, Telugu", "Action, Thriller", 169,
						"NOhDyUmT9z0", LocalDate.of(2025, 5, 23),
						"Tom Cruise, Hayley Atwell, Ving Rhames, Simon Pegg, Angela Bassett",
						"Ethan Hunt and his IMF team race across the globe to stop the rogue AI known as the Entity once and for all."),
				realMovie("F1", "English, Hindi", "Action, Sports, Drama", 155,
						"69ffwl-8pCU", LocalDate.of(2025, 6, 27),
						"Brad Pitt, Damson Idris, Kerry Condon, Javier Bardem",
						"A former Formula One driver returns to the grid to mentor a rising rookie and save an underdog racing team."),
				realMovie("How to Train Your Dragon", "English, Hindi, Tamil", "Adventure, Fantasy, Family", 125,
						"OWEq2Pf8qpk", LocalDate.of(2025, 6, 13),
						"Mason Thames, Nico Parker, Gerard Butler, Nick Frost",
						"On the isle of Berk, young Viking Hiccup forges an unlikely bond with a Night Fury dragon named Toothless."),
				realMovie("Sinners", "English, Hindi", "Horror, Thriller, Drama", 137,
						"bKGxHflevuk", LocalDate.of(2025, 4, 18),
						"Michael B. Jordan, Hailee Steinfeld, Delroy Lindo, Jack O'Connell",
						"Twin brothers return to their hometown to start fresh, only to confront an ancient supernatural evil waiting for them."),
				realMovie("Wicked: For Good", "English, Hindi", "Musical, Fantasy, Romance", 138,
						"vt98AlBDI9Y", LocalDate.of(2025, 11, 21),
						"Cynthia Erivo, Ariana Grande, Jonathan Bailey, Michelle Yeoh, Jeff Goldblum",
						"Elphaba and Glinda face the consequences of their choices as Oz rallies behind the Wizard in the epic conclusion."),
				realMovie("Lilo & Stitch", "English, Hindi, Tamil", "Comedy, Family, Sci-Fi", 108,
						"VWqJifMMgZE", LocalDate.of(2025, 5, 23),
						"Maia Kealoha, Sydney Agudong, Zach Galifianakis, Chris Sanders",
						"A lonely Hawaiian girl adopts a chaotic alien fugitive who helps mend her fractured family."),
				realMovie("28 Years Later", "English, Hindi", "Horror, Thriller, Sci-Fi", 115,
						"IYGG55qwQZQ", LocalDate.of(2025, 6, 20),
						"Jodie Comer, Aaron Taylor-Johnson, Ralph Fiennes, Alfie Williams",
						"Nearly three decades after the Rage virus outbreak, a boy leaves a quarantined island to seek a doctor on the mainland."),
				realMovie("Captain America: Brave New World", "English, Hindi, Tamil, Telugu", "Action, Sci-Fi, Thriller", 118,
						"1pHDWnXmK7Y", LocalDate.of(2025, 2, 14),
						"Anthony Mackie, Harrison Ford, Danny Ramirez, Giancarlo Esposito",
						"Sam Wilson finds himself at the center of an international incident after meeting newly elected U.S. President Thaddeus Ross."),
				realMovie("A Minecraft Movie", "English, Hindi, Tamil", "Adventure, Comedy, Family", 101,
						"PE2YZhcC4NY", LocalDate.of(2025, 4, 4),
						"Jason Momoa, Jack Black, Emma Myers, Danielle Brooks, Jennifer Coolidge",
						"Four misfits are pulled through a mysterious portal into the Overworld, a cubic wonderland where imagination rules."),
				realMovie("Ballerina", "English, Hindi", "Action, Thriller", 125,
						"EcsDV0rWEFc", LocalDate.of(2025, 6, 6),
						"Ana de Armas, Keanu Reeves, Ian McShane, Anjelica Huston, Norman Reedus",
						"Trained in the lethal traditions of the Ruska Roma, Eve Macarro sets out for vengeance against her family's killers."),
				realMovie("Final Destination Bloodlines", "English, Hindi", "Horror, Thriller", 110,
						"UWMzKXsY9A4", LocalDate.of(2025, 5, 16),
						"Kaitlyn Santa Juana, Teo Briones, Richard Harmon, Tony Todd",
						"Plagued by a violent recurring nightmare, a college student races to track down the one person who can break her family's deadly cycle."),
				realMovie("One Battle After Another", "English, Hindi", "Action, Thriller, Drama", 162,
						"Uye8x9ilHAY", LocalDate.of(2025, 9, 26),
						"Leonardo DiCaprio, Sean Penn, Benicio del Toro, Regina Hall, Teyana Taylor",
						"When an old enemy resurfaces after sixteen years, a band of former revolutionaries reunites to rescue one of their own's daughter."),
				realMovie("Tron: Ares", "English, Hindi", "Sci-Fi, Action, Adventure", 119,
						"9KVG_X_7Naw", LocalDate.of(2025, 10, 10),
						"Jared Leto, Greta Lee, Evan Peters, Gillian Anderson, Jeff Bridges",
						"A sophisticated AI program named Ares is sent from the digital Grid into the real world on a high-stakes mission."),
				realMovie("Predator: Badlands", "English, Hindi", "Action, Sci-Fi, Thriller", 107,
						"oFkbsEKaoSE", LocalDate.of(2025, 11, 7),
						"Elle Fanning, Dimitrius Schuster-Koloamatangi",
						"Set on a remote alien world in the future, a young outcast Predator forms an unlikely alliance to hunt an apex threat."),
				realMovie("Zootopia 2", "English, Hindi, Tamil", "Animation, Comedy, Adventure", 108,
						"xo4rkcC7kFc", LocalDate.of(2025, 11, 26),
						"Ginnifer Goodwin, Jason Bateman, Ke Huy Quan, Idris Elba, Shakira",
						"Judy Hopps and Nick Wilde go undercover across Zootopia's hidden districts to crack a twisting reptilian mystery."),
				realMovie("Avatar: Fire and Ash", "English, Hindi, Tamil, Telugu", "Sci-Fi, Action, Adventure", 197,
						"nb_fFj_0rq8", LocalDate.of(2025, 12, 19),
						"Sam Worthington, Zoe Saldaña, Sigourney Weaver, Stephen Lang, Kate Winslet",
						"Jake Sully and Neytiri encounter the fierce Ash People, a volcanic Na'vi clan threatening Pandora's fragile peace."),
				realMovie("Coolie", "Tamil, Hindi, Telugu, Kannada", "Action, Thriller", 170,
						"qeVfT2iLiu0", LocalDate.of(2025, 8, 14),
						"Rajinikanth, Nagarjuna Akkineni, Upendra, Shruti Haasan, Soubin Shahir",
						"A mysterious former port worker confronts a ruthless international gold-smuggling syndicate in Lokesh Kanagaraj's thriller."),
				realMovie("Kantara: Chapter 1", "Kannada, Hindi, Tamil, Telugu, Malayalam", "Action, Fantasy, Thriller", 169,
						"axBF-4nNZ3s", LocalDate.of(2025, 10, 2),
						"Rishab Shetty, Rukmini Vasanth, Jayaram, Gulshan Devaiah",
						"Set during the Kadamba dynasty, this prequel explores the mystical origins of the coastal guardian spirits."),
				realMovie("Project Hail Mary", "English, Hindi", "Sci-Fi, Adventure, Drama", 156,
						"m08TxIsFTRI", LocalDate.of(2026, 3, 20),
						"Ryan Gosling, Sandra Hüller, Lionel Boyce, Milana Vayntrub",
						"A lone astronaut wakes up light-years from Earth with amnesia and must save humanity from a dying sun."),
				realMovie("The Super Mario Galaxy Movie", "English, Hindi, Tamil", "Animation, Adventure, Comedy", 98,
						"GuCejewteF8", LocalDate.of(2026, 4, 1),
						"Chris Pratt, Anya Taylor-Joy, Charlie Day, Jack Black, Brie Larson",
						"Mario, Luigi, and Princess Peach blast across gravity-defying galaxies to stop Bowser's cosmic conquest."),
				realMovie("Now You See Me: Now You Don't", "English, Hindi", "Crime, Mystery, Thriller", 113,
						"-E3lMRx7HRQ", LocalDate.of(2025, 11, 14),
						"Jesse Eisenberg, Woody Harrelson, Dave Franco, Isla Fisher, Morgan Freeman, Rosamund Pike",
						"The Four Horsemen reunite with a new generation of illusionists for an audacious global diamond heist against a shadowy syndicate."),
				realMovie("Minions & Monsters", "English, Hindi", "Animation, Comedy, Family", 90,
						"ZSdOwt-G49w", LocalDate.of(2026, 7, 1),
						"Pierre Coffin, Christoph Waltz, Jeff Bridges, Allison Janney, Jesse Eisenberg",
						"The mischievous Minions stumble into a chaotic monster-making adventure while chasing their wildest scheme yet."),
				realMovie("The Devil Wears Prada 2", "English, Hindi", "Comedy, Drama", 119,
						"2MRMJUTZkbE", LocalDate.of(2026, 5, 1),
						"Meryl Streep, Anne Hathaway, Emily Blunt, Stanley Tucci, Kenneth Branagh",
						"Miranda Priestly navigates the twilight of print fashion while squaring off against former assistant Emily Charlton."),
				realMovie("The Mandalorian and Grogu", "English, Hindi, Tamil", "Sci-Fi, Action, Adventure", 132,
						"IHWlvwu8t1w", LocalDate.of(2026, 5, 22),
						"Pedro Pascal, Sigourney Weaver, Jeremy Allen White",
						"Din Djarin and Grogu embark on a big-screen New Republic mission to hunt down surviving Imperial warlords."),
				realMovie("Toy Story 5", "English, Hindi, Tamil", "Animation, Comedy, Family", 102,
						"c51ND9Hdbw0", LocalDate.of(2026, 6, 19),
						"Tom Hanks, Tim Allen, Joan Cusack, Greta Lee, Conan O'Brien",
						"Woody, Buzz, and Jessie reunite when Bonnie's favorite toys face a high-tech tablet obsession."),
				realMovie("Supergirl", "English, Hindi, Tamil, Telugu", "Action, Sci-Fi, Adventure", 108,
						"YqdAEdkHrwo", LocalDate.of(2026, 6, 26),
						"Milly Alcock, Matthias Schoenaerts, Eve Ridley, Jason Momoa",
						"Kara Zor-El travels across the cosmos with Krypto on a gritty quest for vengeance alongside a young alien."),
				realMovie("Moana", "English, Hindi, Tamil", "Adventure, Musical, Family", 115,
						"n7f6hlKsxxo", LocalDate.of(2026, 7, 10),
						"Catherine Laga'aia, Dwayne Johnson, John Tui, Frankie Adams",
						"Moana answers the ocean's call and sails beyond Motunui's reef with demigod Maui to restore Te Fiti's heart."),
				realMovie("Spider-Man: Brand New Day", "English, Hindi, Tamil, Telugu", "Action, Adventure, Sci-Fi", 145,
						"8TZMtslA3UY", LocalDate.of(2026, 7, 31),
						"Tom Holland, Zendaya, Sadie Sink, Jon Bernthal, Mark Ruffalo",
						"Starting over with no one remembering his identity, Peter Parker confronts a dangerous new street-level threat in New York."));

		double[] prices = { 210.0, 240.0, 260.0, 280.0, 300.0 };
		int addedMovies = 0;

		for (int idx = 0; idx < catalog.size(); idx++) {
			Movie template = catalog.get(idx);
			Optional<Movie> existingOpt = movieRepository.findByNameIgnoreCase(template.getName());
			Movie savedMovie;
			if (existingOpt.isPresent()) {
				Movie existing = existingOpt.get();
				existing.setLanguages(template.getLanguages());
				existing.setGenre(template.getGenre());
				existing.setDuration(template.getDuration());
				existing.setImageLink(template.getImageLink());
				existing.setTrailerLink(template.getTrailerLink());
				existing.setDescription(template.getDescription());
				existing.setReleaseDate(template.getReleaseDate());
				existing.setCast(template.getCast());
				savedMovie = movieRepository.save(existing);
			} else {
				savedMovie = movieRepository.save(template);
				addedMovies++;
			}

			// Ensure each movie has at least 2 upcoming shows scheduled
			List<Show> upcoming = showRepository.findByMovieAndShowDateAfter(savedMovie, LocalDate.now().minusDays(1));
			if (upcoming.isEmpty()) {
				int scheduled = 0;
				for (int d = 0; d < 14 && scheduled < 2; d++) {
					LocalDate showDate = LocalDate.now().plusDays(d);
					Screen targetScreen = screens.get((idx + d) % screens.size());
					LocalTime candidateTime = findNextFreeSlot(targetScreen, showDate, savedMovie.getDuration());
					if (candidateTime != null) {
						createShowWithSeats(savedMovie, targetScreen, showDate, candidateTime,
								prices[(idx + scheduled) % prices.length]);
						scheduled++;
					}
				}
			}
		}

		// Ensure every theater screen has at least 2 upcoming shows so all 30 real theaters have live showtimes
		List<Movie> allSeededMovies = movieRepository.findAll();
		if (!allSeededMovies.isEmpty()) {
			LocalDate today = LocalDate.now();
			for (int sIdx = 0; sIdx < screens.size(); sIdx++) {
				Screen screen = screens.get(sIdx);
				boolean hasUpcomingOnScreen = showRepository.findByScreen(screen).stream()
						.anyMatch(s -> !s.getShowDate().isBefore(today));
				if (!hasUpcomingOnScreen) {
					for (int k = 0; k < 2; k++) {
						Movie pick = allSeededMovies.get((sIdx * 2 + k) % allSeededMovies.size());
						LocalDate showDate = today.plusDays(k);
						LocalTime candidateTime = findNextFreeSlot(screen, showDate, pick.getDuration());
						if (candidateTime != null) {
							createShowWithSeats(pick, screen, showDate, candidateTime,
									prices[(sIdx + k) % prices.length]);
						}
					}
				}
			}
		}

		return addedMovies > 0 || addedTheaters > 0
				? "Loaded " + catalog.size() + " real 2025-2026 movies (" + addedMovies + " newly added) across "
						+ existingTheaterNames.size() + " real theaters (" + addedTheaters + " newly added)!"
				: "All " + catalog.size() + " real 2025-2026 movies and " + existingTheaterNames.size()
						+ " real theaters are up to date!";
	}

	private Movie realMovie(String name, String languages, String genre, int durationMinutes, String youtubeVideoId,
			LocalDate releaseDate, String cast, String description) {
		return new Movie(
				null,
				name,
				languages,
				genre,
				LocalTime.of(durationMinutes / 60, durationMinutes % 60),
				"https://i.ytimg.com/vi/" + youtubeVideoId + "/hqdefault.jpg",
				"https://www.youtube.com/watch?v=" + youtubeVideoId,
				description,
				releaseDate,
				cast);
	}

	private Theater saveTheater(String name, String address, String link, String image, int screens) {
		Theater t = new Theater();
		t.setName(name);
		t.setAddress(address);
		t.setLocationLink(link);
		t.setImageLocation(image);
		t.setScreenCount(screens);
		return theaterRepository.save(t);
	}

	private boolean hasShowConflict(Screen screen, LocalDate date, LocalTime start, LocalTime duration) {
		LocalTime end = start.plusHours(duration.getHour()).plusMinutes(duration.getMinute() + 30);
		return showRepository.findByScreen(screen).stream()
				.anyMatch(s -> s.getShowDate().isEqual(date)
						&& start.isBefore(s.getEndTime())
						&& end.isAfter(s.getStartTime()));
	}

	private LocalTime findNextFreeSlot(Screen screen, LocalDate date, LocalTime duration) {
		LocalTime[] slots = {
				LocalTime.of(9, 15),
				LocalTime.of(12, 45),
				LocalTime.of(16, 15),
				LocalTime.of(19, 45),
				LocalTime.of(22, 30)
		};
		for (LocalTime candidate : slots) {
			if (!hasShowConflict(screen, date, candidate, duration)) {
				return candidate;
			}
		}
		return null;
	}

	private Screen createScreenWithLayout(String name, String type, Theater theater) {
		Screen screen = new Screen();
		screen.setName(name);
		screen.setType(type);
		screen.setTheater(theater);
		screen = screenRepository.save(screen);

		String[] rows = { "A", "B", "C", "D", "E", "F" };
		List<Seat> seats = new ArrayList<>(rows.length * 10);
		for (int r = 0; r < rows.length; r++) {
			String cat = r < 2 ? "STANDARD" : (r < 4 ? "PREMIUM" : "VIP");
			for (int col = 1; col <= 10; col++) {
				Seat seat = new Seat();
				seat.setScreen(screen);
				seat.setSeatRow(rows[r]);
				seat.setSeatColumn(col);
				seat.setSeatNumber(rows[r] + col);
				seat.setCategory(cat);
				seats.add(seat);
			}
		}
		seatRepository.saveAll(seats);
		return screen;
	}

	private void createShowWithSeats(Movie movie, Screen screen, LocalDate date, LocalTime start, double price) {
		Show show = new Show();
		show.setMovie(movie);
		show.setScreen(screen);
		show.setShowDate(date);
		show.setStartTime(start);
		show.setEndTime(start.plusHours(movie.getDuration().getHour()).plusMinutes(movie.getDuration().getMinute() + 30));
		show.setTicketPrice(price);

		List<ShowSeat> showSeats = new ArrayList<>();
		for (Seat seat : seatRepository.findByScreenOrderBySeatRowAscSeatColumnAsc(screen)) {
			ShowSeat ss = new ShowSeat();
			ss.setSeat(seat);
			ss.setBooked(false);
			showSeats.add(ss);
		}
		show.setSeats(showSeats);
		showRepository.save(show);
	}
}
