# ClearPath: Real-Time Vehicle-to-Vehicle (V2V) Ambulance Alert System

A real-time Vehicle-to-Vehicle (V2V) Emergency Traffic Clearance System built with Java 17, Spring Boot 3.3.4, PostGIS/In-Memory Spatial Math, WebSockets (STOMP), and Leaflet PWA.

ClearPath uses civilians' smartphones and traffic police devices as virtual vehicles—requiring **no additional vehicle hardware or OBD-II sensors**.

---

## 1. Important: Geolocation API Security Requirement

> [!IMPORTANT]
> Modern browsers enforce that the **W3C Geolocation API** is only accessible within a **Secure Context**:
> - Over **HTTPS** (e.g. `https://clearpath-m8dk.onrender.com` or custom domains with TLS)
> - Or locally on **`http://localhost`** / `http://127.0.0.1`
>
> If accessed over plain unencrypted HTTP on a non-localhost IP/domain, browsers automatically disable location access. Always use HTTPS in production.

---

## 2. Core Capabilities & Architecture

- **Dual-Role Access Control**:
  - **Traffic Police (`ROLE_OFFICER` / `POLICE`)**: Spot ambulances, choose direction of travel, broadcast alerts, manage duty shifts, and mark ambulances as passed.
  - **Civilian (`ROLE_CIVILIAN`)**: View-only alert receiver. Automatically shares live background location and receives instant audio sirens, distance countdowns, and directional guidance when an ambulance approaches.
- **Backend-Enforced Security**:
  - Authentication tokens (JWT) embed user roles (`ROLE_OFFICER` or `ROLE_CIVILIAN`).
  - Reporting and dispatch endpoints (`POST /api/alerts`, `POST /api/ambulance/**`, `POST /api/duty/**`, `POST /api/location/confirm`) are strictly restricted to police officers. Any civilian attempt returns **HTTP 403 Forbidden**.
  - Civilians can never create, modify, or acknowledge ambulance reports.
- **Pluggable Civilian Email & Phone OTP via Resend + Supabase Auth**:
  - Civilian logs in with **Email Address** (plus optional mobile number) and receives a 6-digit verification code via **Resend** (`RESEND_API_KEY`). Falls back cleanly to demo/test code `123456` when `RESEND_API_KEY` is unset.
  - Upon verification, **Supabase Auth** (`SupabaseAuthService`) creates/syncs the Civilian identity in `auth.users` with immutable `app_metadata.clearpath_role = "ROLE_CIVILIAN"` and mints a Supabase JWT verified via JWKS (`/.well-known/jwks.json`).
  - **Traffic Police** retain `POLICE-101` Officer ID + Password login (`ROLE_OFFICER`).
  - PostgreSQL + PostGIS schema with Row Level Security (RLS) is configured on Supabase (`clearpath-v2v`, `https://voatwdmeggmgdmfzxlll.supabase.co`).
- **Delivery-App Style Police Location Confirmation**:
  - Tapping "Start duty" requests GPS location. If denied, displays `"Please allow location access to continue"` and halts.
  - Displays a Leaflet map with a **fixed center pin**. The officer drags the map so the pin points to their exact post and taps **"Confirm Location"**.
  - Frontend extracts `map.getCenter()` and sends it to `POST /api/location/confirm`, saving the confirmed post in the database with timestamp.
- **Silent Civilian Background Telemetry**:
  - Civilian dashboard is view-only. Silently sends GPS updates every ~5 seconds using `watchPosition` to `POST /api/location/update`.
  - Saves latest user coordinates in the database with timestamps.
- **Dynamic Forward-Cone Ambulance Alert Algorithm**:
  - Radius: Candidate must be within 3.0 km Haversine distance.
  - Proximity override: Users within 200m are always alerted for immediate road clearance.
  - Forward-cone filter: For users > 200m ahead, bearing from ambulance to user must be within a ±60° cone along the direction of travel. Users behind the ambulance or outside the corridor are excluded.
  - Dynamic Alert Content: Ambulance heading direction, relative approach vector (e.g. "Ambulance approaching from South"), real-time distance in metres/km, reporting officer ID, badge, and road name.
- **Civilian Screen**:
  - Default idle state: Heading displays **"No ambulance nearby"** with live location sharing indicator.
  - Alert state: Large high-contrast card: *"Ambulance approaching from [direction], [distance] m"*, live distance countdown, small map showing ambulance and user positions.
  - Proximity warning: When distance <= 1000m (1 km), displays prominent prompt: **"Move left and give way safely"**.
  - Strictly view-only with no report buttons.
  - Prominently displays **Logout** button in header and card for easy signout.

---

## 3. Seeded Officer & Civilian Credentials

### Traffic Police Login
- **Authentication**: Officer ID and password verified against official database.
- **Seeded Officers**:
  - Officer ID: `POLICE-101` | Password: `password123` (Inspector Rajesh Kumar, Poonamallee Post)
  - Officer ID: `POLICE-102` | Password: `password123` (SI Vikram Singh, Poonamallee High Rd)
  - Officer ID: `POLICE-103` | Password: `password123` (HC Anita Sharma, Outer Ring Rd)

### Civilian Login
- **Authentication**: Email Address (or Mobile number) + 6-digit OTP via Resend, authenticated with Supabase Auth.
- **Demo / Fallback**: Without `RESEND_API_KEY` set, the UI accepts test code **`123456`** (or the demo code shown on screen).

---

## 4. Environment Variables (Render / Production)

| Variable | Description |
|---|---|
| `RESEND_API_KEY` | Your Resend API key (`re_...`) for emailing 6-digit Civilian OTP codes |
| `RESEND_FROM_EMAIL` | Verified sender address, e.g. `ClearPath Alerts <onboarding@resend.dev>` |
| `SUPABASE_URL` | `https://voatwdmeggmgdmfzxlll.supabase.co` |
| `SUPABASE_ANON_KEY` | Project publishable key (`sb_publishable_...`) |
| `SUPABASE_SERVICE_ROLE_KEY` | Supabase secret/service_role key for server-side Supabase Auth user sync & session minting |
| `DATABASE_URL` | Optional JDBC URL for Supabase PostgreSQL (`jdbc:postgresql://...:6543/postgres?sslmode=require`) |
| `DATABASE_DRIVER` | `org.postgresql.Driver` (when using Supabase Postgres) |
| `DATABASE_USERNAME` | Postgres username from Supabase Connect panel |
| `DATABASE_PASSWORD` | Postgres password from Supabase Connect panel |
| `ALLOW_MOCK_OTP` | Set `false` in strict production to disable fallback code `123456` |

---

## 4. Key Endpoints

### Authentication
- `GET /api/auth/config`: Returns public Supabase & Resend readiness configuration.
- `POST /api/auth/login`: Officer ID + Password -> Returns JWT with `ROLE_OFFICER`.
- `POST /api/auth/civilian/send-otp`: Sends 6-digit OTP via **Resend** email (or demo/phone fallback).
- `POST /api/auth/civilian/verify-otp`: Verifies OTP and issues a **Supabase Auth** JWT (`ROLE_CIVILIAN`) or fallback JWT.
- `POST /api/auth/supabase/session`: Verifies a client-side Supabase Auth `accessToken` via JWKS and syncs Civilian record.

### Location Telemetry
- `POST /api/location/confirm`: Police-only. Saves confirmed center pin post coordinates to DB with timestamp.
- `POST /api/location/update`: Authenticated for both Police and Civilian. Saves latest user coordinates and timestamp to DB.
- `GET /api/location/current`: Returns latest confirmed or telemetry location for the user.

### Emergency Alerts (Police Only - 403 Forbidden for Civilians)
- `POST /api/alerts` or `POST /api/ambulance/report`: Spot ambulance, set travel direction, trigger forward-cone alerts.
- `POST /api/alerts/{id}/ack`: Police acknowledgment ("Clearing the road").
- `POST /api/alerts/{id}/complete`: Spotting officer marks ambulance as passed, broadcasting `ALERT_CLEARED`.

### WebSocket (STOMP over SockJS)
- `/ws`: WebSocket connection endpoint.
- `/user/queue/alerts`: Private real-time alert destination for qualified officers and civilians.
- `/topic/alerts/{id}`: Real-time acknowledgment updates.
- `/topic/alerts/global`: Global broadcasts when alerts are cleared, passed, or expired.

---

## 5. How to Run & Test

### Build and Run with Maven
```bash
mvn clean package -DskipTests
java -jar target/clearpath-backend-1.0.0.jar
```
Or with Spring Boot Maven plugin:
```bash
mvn spring-boot:run
```
Open **`http://localhost:8080`** in your browser.

---

## 6. Testing Dual Roles (Police & Civilian)

You can test the system using two mobile phones or two browser windows (Regular + Incognito):

### Terminal 1: Civilian Device
1. Open `http://localhost:8080` (or your HTTPS deployment).
2. Tap **Civilian**.
3. Enter mobile number `9876543210` and tap **Send OTP**.
4. Enter test OTP **`123456`** and tap **Verify and enter**.
5. Grant browser geolocation permission when prompted.
6. The dashboard displays **"No ambulance nearby"** and begins silent location sharing (e.g. `Sharing — 13.0851, 80.0179`). Notice the prominent **Logout** button.

### Terminal 2: Traffic Police Device
1. Open `http://localhost:8080` in an Incognito window or second phone.
2. Tap **Traffic Police**.
3. Enter `POLICE-101` and password `password123`.
4. Tap **Start duty**.
5. Grant geolocation permission.
6. The delivery-style map appears with a **center pin**. Move the map to place the pin on your exact spot, then tap **"Confirm Location"**.
7. Tap **Ambulance spotted**.
8. Select the ambulance heading direction (e.g. facing towards the civilian's position).
9. Hold **"Hold to dispatch"** for 1.5 seconds to confirm.

### Result:
- **Civilian screen**: Instantly triggers high-visibility siren card with sound & vibration:
  - *"AMBULANCE APPROACHING"*
  - Direction: *"From South"* (dynamically computed approach vector)
  - Distance: *"800 m"* (live Haversine distance)
  - Proximity warning: *"⚠️ Move left and give way safely"*
  - Live Leaflet map showing ambulance and user location.
- **Police screen**: When the ambulance passes, officer taps **"Ambulance passed — clear corridor"**.
- **Civilian screen**: Immediately silences siren and returns to **"No ambulance nearby"**.
