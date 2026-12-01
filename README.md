# 🎬 BookMyTicket — Smart Movie Ticket Booking System

A full-stack **Spring Boot 4 + Thymeleaf + MySQL** cinema booking web application built on **Java 17**. It includes real 2025–2026 movie listings with official embeddable YouTube trailers, 30 real Indian theaters, a colorful modern UI, and smart booking features beyond standard ticketing apps.

---

## ✨ Key Features

- **Real Movie Catalog & Trailers:** Automatically seeds 32 real 2025–2026 movies with distinct, watchable & embeddable official YouTube trailers and quick-view trailer modals.
- **30 Real Indian Theaters:** Pre-seeded multiplexes and iconic cinemas across Bengaluru, Mumbai, New Delhi, Hyderabad, Chennai, Pune, Kolkata, Ahmedabad, and Kochi with screens (`IMAX Laser`, `4DX Motion`, `Dolby Atmos`, `Gold Class`, `Director's Cut`, `4K Laser`, `P[XL]`, `PCX Large Format`), 60 seats per screen (`STANDARD`, `PREMIUM`, `VIP`), and live showtimes.
- **Smart Seat Finder:** Recommends optimal adjacent seats by preference (`SWEET_SPOT`, `VIP_VIEW`, `BUDGET`) and party size (`/api/shows/{showId}/recommend-seats`).
- **10-Minute Temporary Seat Locking:** Locks selected seats per user during checkout to prevent double-booking.
- **Group Watch & Split-Pay:** Create shared group booking sessions with invite links where friends can claim seats and mark individual shares paid before issuing final tickets.
- **Zero-Penalty Seat Swap & Reschedule:** Switch seats within a show or move bookings to another showtime, automatically refunding or handling price differences via the user wallet.
- **Seat-Drop Watchdog & Notifications:** Subscribe to alerts on sold-out or locked shows and receive notifications automatically when seats free up via cancellations.
- **Live Crowd Vibe Meter:** Summarizes real-time occupancy and vibe indicators for each showtime.
- **Verified-Viewer Spoiler-Safe Reviews:** Highlights verified ticket-holder reviews and keeps spoiler reviews collapsed behind a toggle.
- **Dynamic Seat Pricing & Promo Codes:** Tiered pricing (`STANDARD` 1.0x, `PREMIUM` 1.3x, `VIP` 1.6x), wallet balance refunds, QR code tickets (`BMT-XXXXXX`), `.ics` calendar export, and built-in promo codes:
  - `FIRST20` — 20% off (up to ₹150)
  - `WEEKEND15` — 15% off (up to ₹120)
  - `BMT100` — Flat ₹100 off on orders ₹400+
- **Admin Operations Dashboard (`/admin-dashboard`):** Revenue and ticket analytics, QR Ticket Entry Validator (duplicate-entry prevention), demo catalog seeder, and full movie, theater, screen, show, and user management (`/manage-movies`, `/manage-theaters`, `/manage-users`).
- **Direct Sign-Up & Password Reset:** Instant user registration and password updates without OTP blocking.

---

## 🛠️ Tech Stack

- **Backend:** Java 17, Spring Boot 4.0.0, Spring MVC, Spring Data JPA, Spring Validation
- **Frontend:** Thymeleaf, Bootstrap 5, Custom Colorful Theme (`colorful-theme.css`)
- **Database & Cache:** MySQL (runtime), Redis, H2 In-Memory Database (automated tests)
- **Integrations:** Razorpay, Cloudinary, ZXing QR Generator, JavaMail

---

## 🚀 Running Locally

### Prerequisites
- **Java 17**
- **Maven 3.9+** (or included `mvnw` / `mvnw.cmd`)
- **MySQL** running on `localhost:3306` (database `book-my-tickets` is auto-created if missing)
- **Redis** running on `localhost:6379` *(if using Redis ticket draft storage)*

### Start the Application
Run from inside the `book-my-ticket-springboot-thymeleaf-master` directory (where `pom.xml` resides):

```powershell
cd book-my-ticket-springboot-thymeleaf-master
mvn spring-boot:run
```

Open **`http://localhost:9090`** in your browser.

### Default Admin Credentials
On startup, `AdminRegistration` ensures the default admin account exists (configured in `src/main/resources/application.yaml`):
- **Login URL:** `http://localhost:9090/login`
- **Email:** `admin@gmail.com`
- **Password:** `admin`

---

## 🧪 Running Tests

```powershell
cd book-my-ticket-springboot-thymeleaf-master
mvn test
```

The JUnit integration suite (`BookMyTicketApplicationTests`) runs against an in-memory H2 database and covers pricing/YouTube URL utilities, Smart Seat Finder, seat locking & Crowd Vibe Meter, wallet refunds, seat swaps, Seat-Drop alerts, Group Watch split-pay, QR check-in validation, admin movie deletion, and web/API endpoints.
