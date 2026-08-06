package com.ghanaairwatch.service;

import com.ghanaairwatch.dto.AirQualityResponse;
import com.ghanaairwatch.entity.AirQualityReading;
import com.ghanaairwatch.entity.Location;
import com.ghanaairwatch.repository.AirQualityReadingRepository;
import com.ghanaairwatch.repository.LocationRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

// Handles saving readings to the database and pulling back real history --
// this is what replaces the frontend's randomly generated mock trend data.
// Only one reading per location every 10 minutes is saved, so a dashboard
// that polls every few seconds doesn't flood the history table with rows
// (which also kept skewing the old AQI forecast).
@Service
public class HistoryService {

    private static final long MIN_MS_BETWEEN_READINGS = 10 * 60 * 1000L;

    private final AirQualityReadingRepository readingRepository;
    private final LocationRepository locationRepository;

    public HistoryService(AirQualityReadingRepository readingRepository, LocationRepository locationRepository) {
        this.readingRepository = readingRepository;
        this.locationRepository = locationRepository;
    }

    public void recordReading(Location location, AirQualityResponse reading) {
        AirQualityReading latest = readingRepository.findFirstByLocationIdOrderByRecordedAtDesc(location.getId());
        if (latest != null && Instant.now().toEpochMilli() - latest.getRecordedAt().toEpochMilli() < MIN_MS_BETWEEN_READINGS) {
            return;
        }

        AirQualityReading entity = new AirQualityReading(
                location,
                reading.aqi(),
                reading.pm25(),
                reading.pm10(),
                reading.o3(),
                reading.no2(),
                reading.so2(),
                reading.co(),
                reading.temperature(),
                reading.humidity(),
                reading.windSpeed(),
                reading.windDirection(),
                reading.pressure(),
                reading.rain(),
                reading.weatherDescription(),
                Instant.now()
        );
        readingRepository.save(entity);
    }

    public List<AirQualityReading> getHistory(Long locationId, int days) {
        Instant since = Instant.now().minus(days, ChronoUnit.DAYS);
        return readingRepository.findByLocationIdAndRecordedAtAfterOrderByRecordedAtAsc(locationId, since);
    }
}
