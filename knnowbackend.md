# Airly — Backend: How the App Works (Deep Dive)

This document walks through the entire backend of the **Airly** app. It is a
Spring Boot REST API that tracks air quality across Ghanaian cities, converts raw
pollution data into practical health guidance, stores historical readings, and
authenticates users.

---

## 1. Big Picture

The backend sits **between the frontend (React) and external weather providers**.
The frontend never talks to a pollution/weather API directly. Instead:

1. The browser calls the backend on `http://localhost:8080/api/...`
2. The backend calls **Open-Meteo** (air quality + weather) on the server side.
3. The backend converts the response, saves a copy to the local H2 database, and
   returns a clean JSON DTO to the browser.
4. Every saved copy builds up real history over time, so trends are not mocked.

The purpose of the layer in between:
- Keeps API configuration (no keys here, but a secret pattern) off the browser.
- Runs health-risk/advice logic in **one trusted place** instead of duplicating
  it in every frontend client.
- Persists readings so the app accumulates genuine historical data.

---

## 2. Tech Stack

| Concern | Choice |
|---|---|
| Language | Java 21 |
| Framework | Spring Boot 3.3.4 |
| REST clients | WebClient (Spring WebFlux, used in blocking style with `.block()`) |
| Database | H2 (file-based, at `data/airly.mv.db`) via Spring Data JPA / Hibernate |
| Auth | Spring Security + JWT (jjwt 0.12.6), stateless, BCrypt password hashing |
| Validation | spring-boot-starter-validation |
| Build | Maven with the wrapper (`mvnw.cmd`) — no separate Maven install needed |
| Lombok | `@Getter/@Setter/@NoArgsConstructor` on entities to cut boilerplate |

External data providers (both from **Open-Meteo**, free and keyless):
- Air quality: `https://air-quality-api.open-meteo.com/v1/air-quality` (CAMS/ECMWF model)
- Weather: `https://api.open-meteo.com/v1/forecast`

Note in `application.properties`: the project switched away from OpenWeatherMap
because its model returned implausibly clean values for West African cities
(e.g. Accra AQI ~11 "Good"), while CAMS data says ~65 "Moderate".

---

## 3. Project Structure

```
src/main/java/com/ghanaAirly/
├── AirlyBackendApplication.java   # Spring Boot entry point
├── controller/   # REST endpoints (one class per feature)
├── service/      # business logic (weather, history, health risk, chat, etc.)
├── repository/   # Spring Data JPA interfaces (SQL auto-generated)
├── entity/       # database models (User, Location, AirQualityReading, FavoriteLocation)
├── dto/          # request/response records
├── security/     # JWT issuing, filtering, and the security filter chain
├── exception/    # global error -> JSON handler
└── config/       # CORS rules and startup data seeding
src/main/resources/
├── application.properties   # all configuration
└── templates/welcome.html   # landing page served at "/"
src/test/java/...            # one smoke test for the welcome page
```

---

## 4. Startup / Boot Sequence

`AirlyBackendApplication.main()` calls `SpringApplication.run(...)`:

1. Spring Boot starts an embedded Tomcat on port **8080** (`server.port=8080`).
2. Hibernate connects to `jdbc:h2:file:./data/airly` and auto-creates/updates
   tables from the `@Entity` classes (`spring.jpa.hibernate.ddl-auto=update`).
   The `data/` folder already contains `airly.mv.db`, so data persists.
3. **`DataSeeder`** (a `CommandLineRunner`) runs once. If the `locations` table is
   empty, it inserts **22 Ghanaian cities** with name, region, latitude and
   longitude (e.g. Accra 5.6037, -0.187; Kumasi; Tamale; Wa; Techiman; ... all
   16 administrative regions covered). This keeps the backend in sync with the
   frontend's known city list.
4. Security config builds the filter chain (see section 6).
5. The H2 web console is enabled at `http://localhost:8080/h2-console`.

---

## 5. Data Layer

### 5.1 Entities (tables)

**`Location`** (`locations`)
- `id`, `name`, `region`, `lat`, `lon`.
- Represents a city the app can check. Coordinates are what get sent to Open-Meteo.

**`AirQualityReading`** (`air_quality_readings`) — one row = one snapshot
- `id`, `location` (ManyToOne → locations), `aqi`, `pm25`, `pm10`, `o3`, `no2`,
  `so2`, `co`, `temperature`, `humidity`, `windSpeed`, `windDirection`, `pressure`,
  `rain`, `weatherDescription`, `recordedAt`.
- This is what makes real history possible.

**`User`** (`users`)
- `id`, `username` (unique), `email` (unique), `passwordHash` (BCrypt — never
  plain text), `createdAt`.

**`FavoriteLocation`** (`favorite_locations`) — join table user ↔ location
- `id`, `user` (ManyToOne), `location` (ManyToOne), `savedAt`.

### 5.2 Repositories

Plain Spring Data JPA interfaces — the SQL is derived from method names:

- **`LocationRepository`** — adds `findByNameIgnoreCase(String)`.
- **`AirQualityReadingRepository`** —
  - `findByLocationIdAndRecordedAtAfterOrderByRecordedAtAsc(locationId, after)`
    → history, oldest→newest.
  - `findFirstByLocationIdOrderByRecordedAtDesc(locationId)` → latest reading
    (used for de-duplication).
- **`UserRepository`** — `findByUsername`, `existsByUsername`, `existsByEmail`.
- **`FavoriteLocationRepository`** — `findByUserOrderBySavedAtDesc`,
  `findByIdAndUser`, `existsByUserAndLocation`.

---

## 6. Security (JWT Auth)

### 6.1 `SecurityConfig`
- `@EnableWebSecurity`, stateless sessions (no JSESSIONID, no server-side sessions).
- CSRF disabled (stateless API), CORS enabled, frame options disabled for H2 console.
- **Public (permitAll):** OPTIONS on everything, plus `/api/auth/**`, `/api/locations`,
  `/api/air-quality/**`, `/api/weather/**`, `/api/health-analytics/**`,
  `/api/health-risk/**`, `/api/exposure/**`, `/api/health-score/**`, `/api/chat/**`,
  `/api/compare/**`, `/api/alerts/**`, `/api/heatmap/**`, `/api/predictions/**`,
  and `/h2-console/**`.
- **Everything else requires authentication** — in practice only
  `/api/users/me/favorites/**` is protected.
- `JwtAuthFilter` is inserted before the username/password filter.

### 6.2 `JwtService`
- Creates the HMAC-SHA key from `jwt.secret` (from env `JWT_SECRET` or a dev
  fallback in `application.properties`).
- `generateToken(User)` → JWT with `subject` = username, a `uid` claim = user id,
  `issuedAt`, and `expiration` = now + `jwt.expiration-ms` (86400000 ms = 24 h).
- `extractUsername(token)` verifies signature and expiry, returns the subject,
  or throws if invalid/tampered/expired.

### 6.3 `JwtAuthFilter` (OncePerRequestFilter)
On every request:
1. Reads the `Authorization` header.
2. If it starts with `Bearer ` and there's no auth yet: extracts the token,
   gets the username, loads the `User` from the DB, and if found sets an
   `UsernamePasswordAuthenticationToken` into the `SecurityContext`.
3. Any exception (bad/expired token) is swallowed — request just continues as
   anonymous, so public endpoints still work.

### 6.4 `AuthController`
- **POST `/api/auth/register`** — validates username/email non-blank, password ≥ 8
  chars; rejects duplicates; trims username, lower-cases email, BCrypt-hashes the
  password, saves the user, returns `AuthResponse(token, userId, username, email)`.
- **POST `/api/auth/login`** — looks up the user by username, `passwordEncoder
  .matches()` the password, returns the same `AuthResponse`. Wrong credentials →
  `IllegalArgumentException("Invalid username or password.")`.

---

## 7. External API Integration (Open-Meteo)

### 7.1 `WeatherService`
Calls `{openmeteo.weather.base-url}?latitude=..&longitude=..&current=temperature_2m,
relative_humidity_2m,wind_speed_10m,wind_direction_10m,surface_pressure,rain,
weather_code&timezone=UTC`.

Maps the response to `WeatherResponse(temperature, humidity, windSpeed,
windDirection, pressure, rain, description, timestamp)`. The `weather_code`
(WMO code) is translated to human text by `describe()` (0 → "Clear sky",
3 → "Overcast", 61/63/65 → "Rain", 95 → "Thunderstorm", etc.).

### 7.2 `AirQualityService`
Two main methods:

**`fetchCurrent(lat, lon)`** → `AirQualityResponse`
- URL: `{openmeteo.air.base-url}?latitude=..&longitude=..&current=pm2_5,pm10,
  nitrogen_dioxide,sulphur_dioxide,carbon_monoxide,ozone,us_aqi&timezone=UTC&forecast_days=1`.
- Reads `us_aqi` (US AQI computed from all pollutants, 0–500), PM2.5, PM10,
  O3, NO2, SO2, CO. CO is divided by 1000 (µg/m³ → mg/m³).
- Also calls `weatherService.fetch(...)` so the single response carries both
  pollution **and** weather — the dashboard only needs this one call.
- Returns a single `AirQualityResponse` record with timestamp = now.

**`fetchPrediction(lat, lon)`** → `PredictionResponse`
- URL: `{...}?latitude=..&longitude=..&current=us_aqi&hourly=us_aqi&forecast_days=7&timezone=UTC`.
- Returns `currentAqi`, plus `oneHour` (+1h), `sixHours` (+6h), `tomorrow` (+24h)
  picked from the hourly array starting at the first hour ≥ now.
- Builds `series` = hourly AQI for the next 24 hours.
- `dailyForecast(...)` averages the 7 days of hourly data per calendar day,
  skipping nulls and days with fewer than 12 valid hours → `daily`.
- If no hourly data is available, it falls back to a flat line of the current AQI.

The private records (`OpenMeteoResponse`, `OpenMeteoCurrent`, `OpenMeteoHourly`)
match the exact JSON shape from Open-Meteo; Jackson ignores extra fields.

---

## 8. Every Endpoint in Detail

### 8.1 Public endpoints

| Method & URL | What happens |
|---|---|
| **GET `/`** | Serves `welcome.html` (branding landing page). |
| **GET `/api/locations`** | Returns all rows from `locations` (the 22 seeded cities). |
| **GET `/api/air-quality?locationId=1`** | Looks up the location, `fetchCurrent` (air + weather from Open-Meteo), **records the reading** into history (rate-limited), returns `AirQualityResponse`. |
| **GET `/api/air-quality/history?locationId=1&days=7`** | Returns stored `AirQualityReading` entities for that location recorded within the last `days` days, oldest→newest. |
| **GET `/api/weather?locationId=1`** | Just the weather half via `WeatherService` (also already inside the air-quality response). |
| **GET `/api/predictions?locationId=1`** | Fetches current (and records it), then `fetchPrediction` for +1h/+6h/tomorrow + 24h hourly series + 7-day daily outlook. |
| **GET `/api/health-analytics?locationId=1&profile=asthma`** | Fetches live AQI (no history save) → `HealthRiskCalculator.analyze(aqi, profileId)`. Profile id in {general, asthma, child, elderly}. |
| **POST `/api/health-risk?locationId=1`** | Body = `HealthProfile` (`age`, `gender`, `asthma`, `heartDisease`, `pregnancy`, `outdoorActivity`, `smoking`). Fetches live AQI (records it) → **full risk engine** → `HealthRiskResponse`. |
| **POST `/api/health-score?locationId=1`** | Same body → `HealthScoreService.score(...)` → `HealthScoreResponse` (0–100, higher = better). |
| **GET `/api/exposure?locationId=1&hours=6&activity=jogging`** | Fetches live AQI → `ExposureService.calculate` → `ExposureResponse`. |
| **GET `/api/chat?locationId=1&q=Can I jog today?`** | Rule-based assistant → `ChatResponse` (plain-language reply + AQI + risk band). |
| **GET `/api/compare?locationIds=1,2,3`** | For each id: fetch current reading → `CompareCityResponse`. Throws if the list is empty or an id is unknown. |
| **GET `/api/alerts/check?locationId=1`** | Fetches live AQI → `AlertService.check` → `AlertResponse` (isAlert when AQI > 150). |
| **GET `/api/heatmap`** | Generates an interpolated AQI grid across Ghana → `List<HeatmapPoint>`. |

### 8.2 Protected endpoints (need `Authorization: Bearer <token>`)

| Method & URL | What happens |
|---|---|
| **POST `/api/auth/register`** | Create account → returns JWT token. |
| **POST `/api/auth/login`** | Verify credentials → returns JWT token. |
| **GET `/api/users/me/favorites`** | Lists the logged-in user's saved places, newest saved first. |
| **POST `/api/users/me/favorites?locationId=1`** | Saves a location (rejects duplicates). |
| **DELETE `/api/users/me/favorites/{id}`** | Removes one of the user's saved places (only own rows). |

The favorites endpoints resolve "current user" from `SecurityContextHolder`
(username set by `JwtAuthFilter`) and look the user back up in the DB.

---

## 9. Business Logic (the "smarts")

### 9.1 `HealthRiskCalculator` — the shared rule engine
Reused by health-analytics, health-risk, health-score, chat, alerts, and heatmap.

**AQI colour bands** (`BANDS`, used by `levelFor(aqi)` / `colorFor(aqi)`):
- ≤50 "Good" `#4FD8A8`
- ≤100 "Moderate" `#F0D23C`
- ≤150 "Unhealthy for sensitive groups" `#F0A23C`
- ≤200 "Unhealthy" `#EF6F5B`
- else "Very unhealthy" `#C94F4F`

**`aqiBaseScore(aqi)`** — bucket the AQI into a 0–100 base risk score:
- ≤50 → 5; ≤100 → 20; ≤150 → 40; ≤200 → 60; ≤300 → 80; else 95.

**`personalRiskPoints(HealthProfile)`** — additive personal factors:
- age ≥65 or ≤5 → +15; age 50–64 → +8
- asthma → +15; heartDisease → +15; pregnancy → +10
- smoking current → +12; former → +5
- outdoorActivity high → +10; medium → +5

**`riskScore(aqi, profile)`** = min(100, aqiBase + personal).

**`levelForScore(score)`**: <25 Low, <50 Moderate, <75 High, else Very High.

**`analyze(aqi, profile)`** → `HealthRiskResponse(riskLevel, colorHex, riskScore,
recommendations, reasoning)` where:
- color comes from `colorFor(level)` (Low=green, Moderate=yellow, High=orange,
  Very High=red).
- `adviceFor(...)` builds advice rules dynamically: high score → avoid outdoor
  activity; current smoker → quit smoking note; aqi>100 → limit outdoors;
  pregnancy → hydration/ventilation; asthma → keep inhaler. If none trigger, a
  generic "air quality is favorable" line.
- `basedOn(profile)` produces a "Based on: Pregnancy, Current smoker, ..." summary
  with priority ordering; "General population" if no factors.

**Quick analytics** `analyze(aqi, profileId)`: picks the band, looks up
pre-written advice from `ADVICE` maps (general/asthma/child/elderly), falls back
to "general" for unknown ids → `HealthAnalyticsResponse(riskLevel, colorHex,
advice, healthProfile)`.

### 9.2 `HealthScoreService`
`score(aqi, profile)`:
- `healthScore = clamp(0..100, 100 - (aqiBase + personal/2))` — personal factors
  are **halved** so the number reads "how good is today for you" rather than
  duplicating the risk score.
- Returns `HealthScoreResponse(score, riskLevel, colorHex, aqi, recommendations)`
  reusing `HealthRiskCalculator.analyze` for the level/advice.

### 9.3 `ExposureService`
`calculate(aqi, hours, activity)`:
- Activity factor: resting 0.5, walking (default) 1.0, jogging/running 1.6,
  sports 2.0.
- `exposureIndex = aqi × hours × factor`, rounded to 1 decimal.
- Categories: <200 Low, <400 Moderate, <700 High, else Very High, each with
  tailored guidance text.

### 9.4 `AlertService`
- `isAlert = aqi > 150` (the danger threshold).
- Level/message ladder: >300 Hazardous, >200 Very unhealthy, >150 Unhealthy,
  >100 Unhealthy for sensitive groups, else band label + "No alert."

### 9.5 `ChatAssistant` (rule-based "AI")
Takes the question text (lowercased/trimmed) and the city's **live** AQI+weather:
- empty → help text
- "hi/hello" (short) → greeting + summary
- jog/run/exercise/gym/sport → `joggingAdvice` (thresholds at 150/100/50)
- "mask" → N95 advice by AQI
- "window" → open/closed advice by AQI
- kid/child/school/baby → children advice
- asthma/breath/inhaler/lung → asthma advice
- tomorrow/forecast/predict/future → calls `fetchPrediction` and reports
  +1h/+6h/tomorrow values
- weather/temperature/hot/cold/rain/wind → live weather sentence + summary
- otherwise → generic AQI summary
It also **records the reading to history** on every reply, and echoes back the
AQI + risk band in the response.

### 9.6 `CompareService`
Sequentially fetches current readings for each requested city and returns a row
per city (`CompareCityResponse`). Throws `IllegalArgumentException` for an empty
list or an unknown id.

### 9.7 `HeatmapService`
Builds an AQI map of Ghana:
1. Fetches the current AQI for every seeded location (each in a try/catch —
   a failed station is marked AQI = -1 and skipped).
2. Generates a grid from lat 4.5→11.2 step 0.28, lon -3.5→1.5 step 0.28.
3. For each grid cell, **inverse-distance weighting** over the valid stations:
   weight = 1/(distance + 0.1), AQI = Σ(w·aqi)/Σ(w), clamped to 0–500.
4. Colors each point with the band color via `HealthRiskCalculator.colorFor(aqi)`.
The frontend draws these as colored dots/polygons on a map.

### 9.8 `HistoryService`
- **`recordReading(location, response)`** — de-duplication: only saves if the
  latest stored reading for that location is older than **10 minutes**
  (`MIN_MS_BETWEEN_READINGS`). This stops a polling dashboard from flooding the
  table. Persists every field as an `AirQualityReading`.
- **`getHistory(locationId, days)`** — returns readings since `now - days`,
  ascending.

---

## 10. Example Request Flow

**Dashboard load for Accra (locationId=1):**

1. Browser: `GET /api/air-quality?locationId=1`
2. `AirQualityController` looks up Location 1 (Accra).
3. `AirQualityService.fetchCurrent(5.6037, -0.187)` calls Open-Meteo air API and
   gets back `us_aqi`, pollutants. Inside, `WeatherService` calls Open-Meteo
   forecast for the same coordinates.
4. The two results are combined into `AirQualityResponse`.
5. `HistoryService.recordReading` saves a snapshot (unless one was saved <10 min ago).
6. JSON is returned to the browser.

**User checks "Can I jog today?"**

1. Browser: `GET /api/chat?locationId=1&q=Can I jog today?`
2. `ChatAssistant.reply` fetches live AQI/weather, records it, detects "jog",
   and returns `joggingAdvice` (e.g. "AQI today is 65 (Moderate). A short, easy
   run is fine for most people, but skip it if you're sensitive.").

**User saves Accra as a favourite:**

1. Browser: `POST /api/users/me/favorites?locationId=1` with
   `Authorization: Bearer <token>`.
2. `JwtAuthFilter` validates the token and sets authentication.
3. `FavoriteController.add` resolves the current user, checks the location exists,
   rejects duplicates, saves a `FavoriteLocation`, and returns the new favorite.

---

## 11. Error Handling

`GlobalExceptionHandler` (`@RestControllerAdvice`):
- `IllegalArgumentException` → HTTP 400 with `{"error": "<message>"}`. This is
  used everywhere for "unknown location id", "duplicate favorite", "invalid
  credentials", etc.
- Any other exception → HTTP 500 with `{"error": "Something went wrong: ..."}`.

This keeps raw stack traces out of HTTP responses.

---

## 12. Configuration Summary (`application.properties`)

- `server.port=8080`
- H2 file DB: `jdbc:h2:file:./data/airly`, `ddl-auto=update`, H2 console on.
- Open-Meteo base URLs for air quality and weather (keyless).
- `jwt.secret` (env-overridable), `jwt.expiration-ms=86400000` (24 h).
- CORS allows `http://localhost:5173` and `http://localhost:5174` (Vite dev
  servers) for `/api/**`.

---

## 13. Running It

```powershell
.\mvnw.cmd spring-boot:run
```

Then verify with `GET http://localhost:8080/api/locations`. The app is ready when
you see `Started AirlyBackendApplication in X seconds`.
