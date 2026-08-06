package com.ghanaairwatch.service;

import com.ghanaairwatch.dto.AirQualityResponse;
import com.ghanaairwatch.dto.PredictionPoint;
import com.ghanaairwatch.dto.PredictionResponse;
import com.ghanaairwatch.dto.WeatherResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Fetches live pollutant concentrations AND the AQI forecast from the
// Open-Meteo Air Quality API (CAMS/ECMWF model data, no API key needed), plus
// the current weather from Open-Meteo's forecast API, so the dashboard only
// needs a single call.
//
// We switched from OpenWeatherMap's /air_pollution endpoint because its model
// returns unrealistically clean values for West African cities (e.g. Accra was
// showing PM2.5 of ~2.5 ug/m3 and near-zero NO2/SO2, i.e. AQI 11 "Good",
// while independent CAMS data says ~17 ug/m3, AQI ~65 "Moderate"). Open-Meteo
// also hands us a proper 0-500 US AQI computed from ALL pollutants, not just
// PM2.5, plus a real hourly forecast instead of a linear regression guess.
@Service
public class AirQualityService {

    private static final long HOUR_MS = 3_600_000L;

    private final WebClient webClient;
    private final WeatherService weatherService;
    private final String baseUrl;

    public AirQualityService(
            WebClient.Builder webClientBuilder,
            WeatherService weatherService,
            @Value("${openmeteo.air.base-url}") String baseUrl
    ) {
        this.webClient = webClientBuilder.build();
        this.weatherService = weatherService;
        this.baseUrl = baseUrl;
    }

    public AirQualityResponse fetchCurrent(double lat, double lon) {
        String url = String.format(
                "%s?latitude=%s&longitude=%s&current=pm2_5,pm10,nitrogen_dioxide,sulphur_dioxide,carbon_monoxide,ozone,us_aqi&timezone=UTC&forecast_days=1",
                baseUrl, lat, lon
        );

        OpenMeteoResponse response = webClient.get()
                .uri(url)
                .retrieve()
                .bodyToMono(OpenMeteoResponse.class)
                .block();

        OpenMeteoCurrent c = response.current();
        int aqi = (int) Math.round(c.us_aqi());
        WeatherResponse w = weatherService.fetch(lat, lon);

        return new AirQualityResponse(
                aqi,
                c.pm2_5(),
                c.pm10(),
                c.ozone(),
                c.nitrogen_dioxide(),
                c.sulphur_dioxide(),
                c.carbon_monoxide() / 1000.0,
                w.temperature(),
                w.humidity(),
                w.windSpeed(),
                w.windDirection(),
                w.pressure(),
                w.rain(),
                w.description(),
                Instant.now().toEpochMilli()
        );
    }

    // AQI forecast straight from the Open-Meteo CAMS model: +1h, +6h, +24h,
    // the 24-hour hourly chart and a 7-day daily outlook (the model's maximum
    // forecast horizon). Longer ranges can't come from the weather model, so
    // the frontend shows stored readings for those instead.
    public PredictionResponse fetchPrediction(double lat, double lon) {
        String url = String.format(
                "%s?latitude=%s&longitude=%s&current=us_aqi&hourly=us_aqi&forecast_days=7&timezone=UTC",
                baseUrl, lat, lon
        );

        OpenMeteoResponse response = webClient.get()
                .uri(url)
                .retrieve()
                .bodyToMono(OpenMeteoResponse.class)
                .block();

        int currentAqi = (int) Math.round(response.current().us_aqi());
        List<String> times = response.hourly().time();
        List<Double> values = response.hourly().us_aqi();
        long now = Instant.now().toEpochMilli();

        if (times == null || times.isEmpty()) {
            long t = now;
            List<PredictionPoint> flat = new ArrayList<>();
            for (int h = 0; h <= 24; h++) flat.add(new PredictionPoint(t + h * HOUR_MS, currentAqi));
            return new PredictionResponse(
                    currentAqi, currentAqi, currentAqi, currentAqi, flat, List.of(),
                    "Open-Meteo CAMS forecast", "No hourly forecast available — showing the current AQI flat."
            );
        }

        int last = times.size() - 1;
        int start = 0;
        for (int i = 0; i < times.size(); i++) {
            if (toEpochMillis(times.get(i)) >= now) {
                start = i;
                break;
            }
        }

        double oneHour = valueAt(values, start);
        double sixHours = valueAt(values, start + 6);
        double tomorrow = valueAt(values, start + 24);

        List<PredictionPoint> series = new ArrayList<>();
        for (int h = 0; h <= 24; h++) {
            int idx = Math.min(start + h, last);
            series.add(new PredictionPoint(toEpochMillis(times.get(idx)), values.get(idx)));
        }

        return new PredictionResponse(
                currentAqi, oneHour, sixHours, tomorrow, series, dailyForecast(times, values),
                "Open-Meteo CAMS forecast",
                "Hourly US AQI forecast from the Copernicus Atmosphere Monitoring Service (7-day model horizon)."
        );
    }

    // Aggregate the 7-day hourly model output into one average per calendar day.
    // The CAMS global model doesn't always fill the last forecast days, so null
    // hours are skipped and only days with at least 12 valid hours are returned.
    private List<PredictionPoint> dailyForecast(List<String> times, List<Double> values) {
        Map<String, double[]> byDay = new LinkedHashMap<>();
        for (int i = 0; i < times.size(); i++) {
            Double v = values.get(i);
            if (v == null) continue;
            String day = times.get(i).substring(0, 10);
            double[] agg = byDay.computeIfAbsent(day, k -> new double[2]);
            agg[0] += v;
            agg[1] += 1;
        }
        List<PredictionPoint> daily = new ArrayList<>();
        for (Map.Entry<String, double[]> e : byDay.entrySet()) {
            if (e.getValue()[1] < 12) continue;
            long ts = LocalDateTime.parse(e.getKey() + "T00:00").toInstant(ZoneOffset.UTC).toEpochMilli();
            daily.add(new PredictionPoint(ts, e.getValue()[0] / e.getValue()[1]));
        }
        return daily;
    }

    private double valueAt(List<Double> values, int idx) {
        return values.get(Math.min(idx, values.size() - 1));
    }

    private long toEpochMillis(String isoTime) {
        return LocalDateTime.parse(isoTime).toInstant(ZoneOffset.UTC).toEpochMilli();
    }

    // --- Shapes matching the Open-Meteo Air Quality API's JSON response.
    // All concentrations are in ug/m3; CO is divided by 1000 to mg/m3.
    // Extra JSON fields (time, interval, ...) are ignored by Jackson. ---
    private record OpenMeteoResponse(OpenMeteoCurrent current, OpenMeteoHourly hourly) {}
    private record OpenMeteoCurrent(
            double us_aqi,
            double pm2_5,
            double pm10,
            double nitrogen_dioxide,
            double sulphur_dioxide,
            double carbon_monoxide,
            double ozone
    ) {}
    private record OpenMeteoHourly(List<String> time, List<Double> us_aqi) {}
}
