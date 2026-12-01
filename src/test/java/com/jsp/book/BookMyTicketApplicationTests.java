package com.jsp.book;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import org.thymeleaf.TemplateEngine;

import com.jsp.book.dto.SeatRecommendationDto;
import com.jsp.book.dto.ShowSummaryDto;
import com.jsp.book.entity.BookedTicket;
import com.jsp.book.entity.GroupBookingSession;
import com.jsp.book.entity.MovieReview;
import com.jsp.book.entity.SeatAlert;
import com.jsp.book.entity.Show;
import com.jsp.book.entity.ShowSeat;
import com.jsp.book.entity.User;
import com.jsp.book.repository.ShowRepository;
import com.jsp.book.repository.TicketRepository;
import com.jsp.book.repository.UserNotificationRepository;
import com.jsp.book.repository.UserRepository;
import com.jsp.book.service.AdvancedBookingService;
import com.jsp.book.service.ShowVibeService;
import com.jsp.book.service.SmartSeatFinderService;
import com.jsp.book.util.AES;
import com.jsp.book.util.CloudinaryHelper;
import com.jsp.book.util.EmailHelper;
import com.jsp.book.util.SeatPricingUtil;

@SpringBootTest
class BookMyTicketApplicationTests {

	@Autowired
	private WebApplicationContext webApplicationContext;

	private MockMvc mockMvc;

	@Autowired
	private AdvancedBookingService advancedBookingService;

	@Autowired
	private SmartSeatFinderService smartSeatFinderService;

	@Autowired
	private ShowVibeService showVibeService;

	@Autowired
	private ShowRepository showRepository;

	@Autowired
	private com.jsp.book.repository.MovieRepository movieRepository;

	@Autowired
	private com.jsp.book.repository.TheaterRepository theaterRepository;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private TicketRepository ticketRepository;

	@Autowired
	private UserNotificationRepository notificationRepository;

	@TestConfiguration
	static class StubConfig {
		@Bean
		@Primary
		CloudinaryHelper testCloudinaryHelper() {
			return new CloudinaryHelper("demo", "key", "secret") {
				@Override
				public String saveTicketQr(byte[] qr) {
					return "https://example.com/qr.png";
				}
			};
		}

		@Bean
		@Primary
		EmailHelper testEmailHelper(TemplateEngine templateEngine) {
			return new EmailHelper(new JavaMailSenderImpl(), templateEngine) {
				@Override
				public void sendOtp(int otp, String name, String email) {
				}

				@Override
				public void sendNotificationEmail(String to, String subject, String htmlBody) {
				}
			};
		}
	}

	@BeforeEach
	void setup() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
		advancedBookingService.seedSampleData();
	}

	private User createTestUser(String email, Long mobile) {
		return userRepository.findByEmail(email).orElseGet(() ->
				userRepository.save(new User(null, "Tester", email, mobile, AES.encrypt("pass123"), "USER", false)));
	}

	@Test
	void pricingAndYoutubeHelpersWorkCorrectly() {
		assertEquals(200.0, SeatPricingUtil.calculateSeatPrice(200.0, "STANDARD"));
		assertEquals(260.0, SeatPricingUtil.calculateSeatPrice(200.0, "PREMIUM"));
		assertEquals(320.0, SeatPricingUtil.calculateSeatPrice(200.0, "VIP"));
		assertEquals(100.0, SeatPricingUtil.calculatePromoDiscount("FIRST20", 500.0));
		assertEquals(100.0, SeatPricingUtil.calculatePromoDiscount("BMT100", 450.0));
		assertEquals(0.0, SeatPricingUtil.calculatePromoDiscount("BMT100", 300.0));
		assertEquals("https://www.youtube.com/embed/zSWdZVtXT7E",
				SeatPricingUtil.toYoutubeEmbedUrl("https://www.youtube.com/watch?v=zSWdZVtXT7E"));
	}

	@Test
	void smartSeatFinderRecommendsCenterOptimalSeatsAndRespectsPreferences() {
		Show show = showRepository.findAll().get(0);
		List<SeatRecommendationDto> sweet = smartSeatFinderService.recommendSeats(show, null, 2, "SWEET_SPOT", true);
		assertFalse(sweet.isEmpty());
		assertEquals(2, sweet.get(0).getSeatIds().size());
		assertTrue(sweet.get(0).getScore() >= 70);

		List<SeatRecommendationDto> vip = smartSeatFinderService.recommendSeats(show, null, 2, "VIP_VIEW", true);
		assertFalse(vip.isEmpty());
		assertTrue(vip.get(0).getCategorySummary().contains("VIP"));

		List<SeatRecommendationDto> budget = smartSeatFinderService.recommendSeats(show, null, 2, "BUDGET", true);
		assertFalse(budget.isEmpty());
		assertTrue(budget.get(0).getCategorySummary().contains("STANDARD"));
	}

	@Test
	void showVibeMeterAndSeatLockPreventDoubleBooking() {
		Show show = showRepository.findAll().get(0);
		ShowSummaryDto summary = showVibeService.summarize(show, null);
		assertEquals("Quiet & Chill", summary.getVibeLabel());
		assertEquals(show.getSeats().size(), summary.getAvailableSeats());

		User u1 = createTestUser("lock1@test.com", 9000000001L);
		User u2 = createTestUser("lock2@test.com", 9000000002L);
		List<ShowSeat> target = show.getSeats().subList(0, 2);

		assertTrue(advancedBookingService.lockSeatsForUser(show, target, u1.getId(), 10));
		Show reloaded = showRepository.findById(show.getId()).orElseThrow();
		List<ShowSeat> reloadedTarget = reloaded.getSeats().stream()
				.filter(s -> target.stream().anyMatch(t -> t.getId().equals(s.getId())))
				.toList();
		assertFalse(advancedBookingService.lockSeatsForUser(reloaded, reloadedTarget, u2.getId(), 10));
	}

	@Test
	@Transactional
	void cancellationRefundsWalletTriggersSeatAlertAndSupportsSwapRescheduleAndVerify() throws Exception {
		List<Show> shows = showRepository.findAll();
		Show show = shows.get(0);
		User u1 = createTestUser("flow1@test.com", 9000000011L);
		User watcher = createTestUser("watcher@test.com", 9000000012L);

		// Book 2 VIP seats
		List<ShowSeat> vipSeats = show.getSeats().stream()
				.filter(s -> "VIP".equals(s.getSeat().getCategory()) && !s.isBooked() && !s.isLockedActive())
				.limit(2)
				.toList();

		BookedTicket draft = new BookedTicket();
		draft.setMovieName(show.getMovie().getName());
		draft.setTheaterName(show.getScreen().getTheater().getName());
		draft.setScreenName(show.getScreen().getName());
		draft.setShowDate(show.getShowDate().toString());
		draft.setShowTiming(show.getStartTime().toString());
		draft.setTicketPrice(show.getTicketPrice());
		draft.setShowId(show.getId());
		draft.setOrderId("ORD_TEST_1");
		draft.setSeatNumber(vipSeats.stream().map(s -> s.getSeat().getSeatNumber()).toArray(String[]::new));
		draft.setTicketCount(2);
		draft.setTotalAmount(SeatPricingUtil.calculateSeatsTotal(show.getTicketPrice(), vipSeats));

		BookedTicket booked = advancedBookingService.finalizeTicket(draft, u1, "PAY_TEST_1", false, 0.0);
		assertEquals("CONFIRMED", booked.getStatus());
		assertNotNull(booked.getTicketCode());

		// Verified movie review
		MovieReview review = advancedBookingService.addReview(show.getMovie().getId(), u1, 5, "Awesome IMAX!", false);
		assertTrue(review.isVerifiedWatcher());

		// Swap to 2 STANDARD seats -> difference refunded to Wallet
		Show refreshedShow = showRepository.findById(show.getId()).orElseThrow();
		Long[] stdIds = refreshedShow.getSeats().stream()
				.filter(s -> "STANDARD".equals(s.getSeat().getCategory()) && !s.isBooked() && !s.isLockedActive())
				.limit(2)
				.map(ShowSeat::getId)
				.toArray(Long[]::new);
		assertNull(advancedBookingService.swapSeats(booked.getId(), stdIds, u1));
		User afterSwapUser = userRepository.findById(u1.getId()).orElseThrow();
		assertTrue(afterSwapUser.getSafeWalletBalance() > 0.0);

		// Watcher sets alert for STANDARD seats, then u1 cancels -> triggers notification + full wallet refund
		SeatAlert alert = advancedBookingService.createSeatAlert(refreshedShow, watcher, 2, "STANDARD", true);
		assertTrue(alert.isActive());

		assertNull(advancedBookingService.cancelTicket(booked.getId(), u1));
		BookedTicket cancelled = ticketRepository.findById(booked.getId()).orElseThrow();
		assertEquals("CANCELLED", cancelled.getStatus());
		assertFalse(notificationRepository.findByUserIdOrderByCreatedAtDesc(watcher.getId()).isEmpty());

		// QR verification rejects cancelled ticket
		var verifyCancelled = advancedBookingService.verifyAndCheckIn(booked.getTicketCode(), true);
		assertFalse((Boolean) verifyCancelled.get("valid"));
	}

	@Test
	void groupWatchAndAdminCheckInFlowWorkEndToEnd() throws Exception {
		Show show = showRepository.findAll().get(1);
		User host = createTestUser("host@test.com", 9000000021L);
		List<ShowSeat> seats = show.getSeats().stream().filter(s -> !s.isBooked() && !s.isLockedActive()).limit(2).toList();

		GroupBookingSession gs = advancedBookingService.createGroupSession(show, seats, host);
		assertEquals("OPEN", gs.getStatus());
		assertEquals(2, gs.getShares().size());

		Long secondShareId = gs.getShares().get(1).getId();
		assertNull(advancedBookingService.claimGroupSeat(gs.getInviteCode(), secondShareId, "Priya", null));
		assertNull(advancedBookingService.markSharePaid(gs.getInviteCode(), secondShareId, null));

		BookedTicket groupTicket = advancedBookingService.finalizeGroupBooking(gs.getInviteCode(), host);
		assertEquals("CONFIRMED", groupTicket.getStatus());
		assertTrue(groupTicket.getGroupMembersSummary().contains("Priya"));

		// First check-in succeeds, second check-in rejects duplicate entry
		var firstScan = advancedBookingService.verifyAndCheckIn(groupTicket.getTicketCode(), true);
		assertTrue((Boolean) firstScan.get("valid"));
		var secondScan = advancedBookingService.verifyAndCheckIn(groupTicket.getTicketCode(), true);
		assertFalse((Boolean) secondScan.get("valid"));
	}

	@Test
	void webEndpointsRenderCleanly() throws Exception {
		var movies = movieRepository.findAll();
		assertTrue(movies.size() >= 32, "Expected at least 32 real 2025-2026 movies");
		assertTrue(theaterRepository.count() >= 30, "Expected at least 30 real theaters");
		assertTrue(movies.stream().noneMatch(m -> "Mickey 17".equals(m.getName()) || "Michael".equals(m.getName())),
				"Unplayable trailer movies should not be seeded");
		assertTrue(movies.stream().anyMatch(m -> "Final Destination Bloodlines".equals(m.getName())),
				"Expected replacement movie Final Destination Bloodlines");
		assertTrue(movies.stream().anyMatch(m -> "One Battle After Another".equals(m.getName())),
				"Expected replacement movie One Battle After Another");
		assertTrue(movies.stream().anyMatch(m -> "Now You See Me: Now You Don't".equals(m.getName())),
				"Expected replacement movie Now You See Me: Now You Don't");
		assertTrue(movies.stream().anyMatch(m -> "Minions & Monsters".equals(m.getName())),
				"Expected replacement movie Minions & Monsters");
		long uniqueTrailers = movies.stream()
				.map(m -> SeatPricingUtil.toYoutubeEmbedUrl(m.getTrailerLink()))
				.peek(embed -> assertNotNull(embed, "Every movie must have a valid embeddable trailer URL"))
				.distinct()
				.count();
		assertEquals(movies.size(), uniqueTrailers, "Every movie must have its own distinct official trailer");

		mockMvc.perform(get("/css/colorful-theme.css"))
				.andExpect(status().isOk());

		mockMvc.perform(get("/main"))
				.andExpect(status().isOk())
				.andExpect(view().name("main"));

		Show show = showRepository.findAll().get(0);
		mockMvc.perform(get("/book/movie/" + show.getMovie().getId()))
				.andExpect(status().isOk())
				.andExpect(view().name("display-shows"));

		mockMvc.perform(get("/selectShows")
				.param("movieId", show.getMovie().getId().toString())
				.param("date", show.getShowDate().toString()))
				.andExpect(status().isOk())
				.andExpect(view().name("display-theaters.html"));

		mockMvc.perform(get("/api/shows/" + show.getId() + "/recommend-seats")
				.param("partySize", "2"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].seatNumbers").isArray());
	}

	@Test
	void registrationAndPasswordResetWorkDirectlyWithoutOtp() throws Exception {
		mockMvc.perform(post("/register")
				.param("name", "Direct User")
				.param("email", "direct@test.com")
				.param("mobile", "9876543210")
				.param("password", "Strong@123")
				.param("confirmPassword", "Strong@123")
				.param("terms", "true"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/login"));

		assertTrue(userRepository.existsByEmail("direct@test.com"));

		mockMvc.perform(post("/reset-password")
				.param("email", "direct@test.com")
				.param("password", "NewPass@123"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/login"));

		User updated = userRepository.findByEmail("direct@test.com").orElseThrow();
		assertEquals("NewPass@123", AES.decrypt(updated.getPassword()));
	}

	@Test
	void adminCanDeleteMovieWithScheduledShows() throws Exception {
		User admin = userRepository.findByEmail("admin@gmail.com").orElseThrow();
		Show existingShow = showRepository.findAll().get(0);

		com.jsp.book.entity.Movie tempMovie = new com.jsp.book.entity.Movie();
		tempMovie.setName("Temp Deletable Movie");
		tempMovie.setLanguages("English");
		tempMovie.setGenre("Drama");
		tempMovie.setDuration(java.time.LocalTime.of(1, 45));
		tempMovie.setImageLink("https://img.youtube.com/vi/Ox8ZLF6cGM0/hqdefault.jpg");
		tempMovie.setTrailerLink("https://www.youtube.com/watch?v=Ox8ZLF6cGM0");
		tempMovie.setDescription("Temporary movie for admin deletion test.");
		tempMovie.setReleaseDate(java.time.LocalDate.of(2025, 5, 1));
		tempMovie.setCast("Test Actor");
		com.jsp.book.entity.Movie savedMovie = movieRepository.save(tempMovie);

		Show tempShow = new Show();
		tempShow.setMovie(savedMovie);
		tempShow.setScreen(existingShow.getScreen());
		tempShow.setShowDate(java.time.LocalDate.now().plusDays(15));
		tempShow.setStartTime(java.time.LocalTime.of(10, 0));
		tempShow.setEndTime(java.time.LocalTime.of(11, 45));
		tempShow.setTicketPrice(200.0);
		tempShow.setSeats(List.of());
		Show savedShow = showRepository.save(tempShow);

		assertTrue(showRepository.existsByMovie(savedMovie));

		mockMvc.perform(get("/manage-movies").sessionAttr("user", admin))
				.andExpect(status().isOk());

		mockMvc.perform(get("/delete-movie/" + savedMovie.getId()).sessionAttr("user", admin))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/manage-movies"))
				.andExpect(flash().attributeExists("pass"));

		assertTrue(movieRepository.findById(savedMovie.getId()).isEmpty());
		assertFalse(showRepository.existsById(savedShow.getId()));
	}
}
