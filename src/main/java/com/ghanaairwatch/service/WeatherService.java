package com.ghanaairwatch.service;

import com.ghanaairwatch.dto.WeatherResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Instant;

// Fetches live weather (temperature, humidity, wind, pressure, rain) from
// Open-Meteo's free forecast API. No API key needed, and it covers West
// Africa as well as anywhere else. temperature_2m comes back in °C already,
// so no conversion is needed. We switched away from OpenWeatherMap so the
// whole app relies on one provider.
@Service
public class WeatherService {

    private final WebClient webClient;
    private final String baseUrl;

    public WeatherService(
            WebClient.Builder webClientBuilder,
            @Value("${openmeteo.weather.base-url}") String baseUrl
    ) {
        this.webClient = webClientBuilder.build();
        this.baseUrl = baseUrl;
    }

    public WeatherResponse fetch(double lat, double lon) {
        String url = String.format(
                "%s?latitude=%s&longitude=%s&current=temperature_2m,relative_humidity_2m,wind_speed_10m,wind_direction_10m,surface_pressure,rain,weather_code&timezone=UTC",
                baseUrl, lat, lon
        );

        OpenMeteoWeather w = webClient.get()
                .uri(url)
                .retrieve()
                .bodyToMono(OpenMeteoWeather.class)
                .block();

        OpenMeteoCurrent c = w.current();

        return new WeatherResponse(
                c.temperature_2m(),
                c.relative_humidity_2m(),
                c.wind_speed_10m(),
                c.wind_direction_10m(),
                c.surface_pressure(),
                c.rain(),
                describe(c.weather_code()),
                Instant.now().toEpochMilli()
        );
    }

    // Maps the WMO weather code to a short human-readable description.
    private String describe(int code) {
        return switch (code) {
            case 0 -> "Clear sky";
            case 1 -> "Mainly clear";
            case 2 -> "Partly cloudy";
            case 3 -> "Overcast";
            case 45, 48 -> "Fog";
            case 51, 53, 55 -> "Drizzle";
            case 56, 57 -> "Freezing drizzle";
            case 61, 63, 65 -> "Rain";
            case 66, 67 -> "Freezing rain";
            case 71, 73, 75 -> "Snow";
            case 77 -> "Snow grains";
            case 80, 81, 82 -> "Rain showers";
            case 85, 86 -> "Snow showers";
            case 95 -> "Thunderstorm";
            case 96, 99 -> "Thunderstorm with hail";
            default -> "n/a";
        };
    }

    // --- Shapes matching the Open-Meteo forecast API's JSON response ---
    private record OpenMeteoWeather(OpenMeteoCurrent current) {}
    private record OpenMeteoCurrent(
            double temperature_2m,
            int relative_humidity_2m,
            double wind_speed_10m,
            int wind_direction_10m,
            double surface_pressure,
            double rain,
            int weather_code
    ) {}
}
